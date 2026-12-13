package dev.fugu.map.core.death;

import dev.fugu.map.core.protocol.MapProtocolConstants;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Pure death-record state machine (B-242a section 3.5).
 *
 * <p>States: DROPPED_ON_GROUND, ESCROW_HELD, EMPTY_DEATH, RECOVERED, LOST.
 * Tracked ground-item entities are held in a {@code Set<UUID>} so every removal path
 * (owner/other pickup, hopper, entity removal, merge) decrements stacks exactly once.
 * The 50-record protection pruning is per player: when a player already holds
 * {@link MapProtocolConstants#MAX_DEATH_RECORDS} records, non-active history is pruned
 * in EMPTY_DEATH -&gt; RECOVERED -&gt; LOST priority (oldest diedAtMs first). If all 50 are
 * active, a new active death evicts the oldest active record, while a new EMPTY_DEATH
 * is skipped entirely ({@link PruneDecision#SKIPPED_ACTIVE_PROTECTED}) so active deaths
 * are never displaced by an empty one.</p>
 */
public final class DeathRecordStateMachine {

    public enum State {
        DROPPED_ON_GROUND,
        ESCROW_HELD,
        EMPTY_DEATH,
        RECOVERED,
        LOST;

        public boolean isActive() {
            return this == DROPPED_ON_GROUND || this == ESCROW_HELD;
        }
    }

    public enum RemoveCause {
        UNLOAD,
        MERGE,
        PICKUP,
        DESPAWN,
        VOID,
        FIRE,
        LAVA,
        EXPLOSION,
        OTHER
    }

    public enum PruneDecision {
        ADDED,
        ADDED_AFTER_PRUNING_INACTIVE,
        ADDED_AFTER_EVICTING_OLDEST_ACTIVE,
        SKIPPED_ACTIVE_PROTECTED,
        SKIPPED_ESCROW_CORRELATION,
        DUPLICATE_EXISTS
    }

    public record DeathSnapshot(UUID deathId, UUID playerUuid, String worldName, double x, double y, double z,
            String cause, State state, Optional<UUID> escrowId, long diedAtMs, int totalStacks, int remainingStacks,
            int remainingItems, int recoveredStacks, int lostStacks, Set<UUID> trackedEntityIds) {
        public DeathSnapshot {
            Objects.requireNonNull(deathId, "deathId");
            Objects.requireNonNull(playerUuid, "playerUuid");
            Objects.requireNonNull(worldName, "worldName");
            Objects.requireNonNull(cause, "cause");
            Objects.requireNonNull(state, "state");
            Objects.requireNonNull(escrowId, "escrowId");
            trackedEntityIds = Set.copyOf(Objects.requireNonNull(trackedEntityIds, "trackedEntityIds"));
        }
    }

    public record CreateResult(PruneDecision decision, Optional<DeathSnapshot> snapshot,
            Optional<UUID> evictedDeathId) {
        public CreateResult {
            Objects.requireNonNull(decision, "decision");
            Objects.requireNonNull(snapshot, "snapshot");
            Objects.requireNonNull(evictedDeathId, "evictedDeathId");
        }

        /** Backward-compatible constructor: no record was evicted to make room. */
        public CreateResult(PruneDecision decision, Optional<DeathSnapshot> snapshot) {
            this(decision, snapshot, Optional.empty());
        }

        public boolean recorded() {
            return snapshot.isPresent();
        }
    }

    private static final class MutableRecord {
        final UUID deathId;
        final UUID playerUuid;
        final String worldName;
        final double x;
        final double y;
        final double z;
        final String cause;
        State state;
        final Optional<UUID> escrowId;
        final long diedAtMs;
        final int totalStacks;
        int remainingStacks;
        int remainingItems;
        int recoveredStacks;
        int lostStacks;
        final Set<UUID> trackedEntityIds = new LinkedHashSet<>();

        MutableRecord(UUID deathId, UUID playerUuid, String worldName, double x, double y, double z, String cause,
                State state, Optional<UUID> escrowId, long diedAtMs, int totalStacks, int remainingItems) {
            this.deathId = deathId;
            this.playerUuid = playerUuid;
            this.worldName = worldName;
            this.x = x;
            this.y = y;
            this.z = z;
            this.cause = cause;
            this.state = state;
            this.escrowId = escrowId;
            this.diedAtMs = diedAtMs;
            this.totalStacks = totalStacks;
            this.remainingStacks = totalStacks;
            this.remainingItems = remainingItems;
        }

        DeathSnapshot snapshot() {
            return new DeathSnapshot(deathId, playerUuid, worldName, x, y, z, cause, state, escrowId, diedAtMs,
                    totalStacks, remainingStacks, remainingItems, recoveredStacks, lostStacks, trackedEntityIds);
        }
    }

    private record EscrowKey(UUID playerUuid, long serverTick) {
    }

    /** Correlation keys older than this many ticks (relative to the newest tick seen) are purged. */
    public static final long ESCROW_CORRELATION_TTL_TICKS = 200L;
    /** Hard cap on retained correlation keys; the eldest keys are evicted beyond this size. */
    public static final int MAX_ESCROW_CORRELATION_KEYS = 4_096;

    private final Map<UUID, MutableRecord> recordsById = new LinkedHashMap<>();
    private final Set<EscrowKey> escrowCorrelationKeys = new LinkedHashSet<>();

    // ---- creation ----

    public synchronized CreateResult createDropped(UUID deathId, UUID playerUuid, String worldName, double x,
            double y, double z, String cause, long diedAtMs, int totalStacks, int remainingItems,
            Set<UUID> trackedEntityIds) {
        validateCommon(deathId, playerUuid, worldName, x, y, z, cause);
        Objects.requireNonNull(trackedEntityIds, "trackedEntityIds");
        if (totalStacks <= 0) {
            throw new IllegalArgumentException("totalStacks must be > 0 for DROPPED_ON_GROUND: " + totalStacks);
        }
        if (remainingItems < 0) {
            throw new IllegalArgumentException("remainingItems must be >= 0: " + remainingItems);
        }
        if (trackedEntityIds.size() > totalStacks) {
            throw new IllegalArgumentException("tracked entities (" + trackedEntityIds.size()
                    + ") must not exceed totalStacks (" + totalStacks + ")");
        }
        PruneDecision decision = pruneDecisionFor(playerUuid, State.DROPPED_ON_GROUND, deathId);
        if (decision == PruneDecision.DUPLICATE_EXISTS) {
            return new CreateResult(decision, Optional.of(recordsById.get(deathId).snapshot()), Optional.empty());
        }
        if (decision == PruneDecision.SKIPPED_ACTIVE_PROTECTED
                || decision == PruneDecision.SKIPPED_ESCROW_CORRELATION) {
            return new CreateResult(decision, Optional.empty(), Optional.empty());
        }
        Optional<UUID> evictedDeathId = applyPrune(playerUuid, State.DROPPED_ON_GROUND, decision);
        MutableRecord record = new MutableRecord(deathId, playerUuid, worldName, x, y, z, cause,
                State.DROPPED_ON_GROUND, Optional.empty(), diedAtMs, totalStacks, remainingItems);
        record.trackedEntityIds.addAll(trackedEntityIds);
        recordsById.put(deathId, record);
        return new CreateResult(decision, Optional.of(record.snapshot()), evictedDeathId);
    }

    public synchronized CreateResult createEscrow(UUID deathId, UUID playerUuid, String worldName, double x,
            double y, double z, String cause, long diedAtMs, long serverTick, UUID escrowId, int totalStacks,
            int totalItems) {
        validateCommon(deathId, playerUuid, worldName, x, y, z, cause);
        Objects.requireNonNull(escrowId, "escrowId");
        if (totalStacks <= 0) {
            throw new IllegalArgumentException("totalStacks must be > 0 for ESCROW_HELD: " + totalStacks);
        }
        if (totalItems < 0) {
            throw new IllegalArgumentException("totalItems must be >= 0: " + totalItems);
        }
        PruneDecision decision = pruneDecisionFor(playerUuid, State.ESCROW_HELD, deathId);
        if (decision == PruneDecision.DUPLICATE_EXISTS) {
            return new CreateResult(decision, Optional.of(recordsById.get(deathId).snapshot()), Optional.empty());
        }
        if (decision == PruneDecision.SKIPPED_ACTIVE_PROTECTED
                || decision == PruneDecision.SKIPPED_ESCROW_CORRELATION) {
            return new CreateResult(decision, Optional.empty(), Optional.empty());
        }
        Optional<UUID> evictedDeathId = applyPrune(playerUuid, State.ESCROW_HELD, decision);
        MutableRecord record = new MutableRecord(deathId, playerUuid, worldName, x, y, z, cause, State.ESCROW_HELD,
                Optional.of(escrowId), diedAtMs, totalStacks, totalItems);
        recordsById.put(deathId, record);
        registerEscrowCorrelationKey(playerUuid, serverTick);
        return new CreateResult(decision, Optional.of(record.snapshot()), evictedDeathId);
    }

    public synchronized CreateResult createEmptyDeath(UUID deathId, UUID playerUuid, String worldName, double x,
            double y, double z, String cause, long diedAtMs, long serverTick) {
        validateCommon(deathId, playerUuid, worldName, x, y, z, cause);
        if (recordsById.containsKey(deathId)) {
            return new CreateResult(PruneDecision.DUPLICATE_EXISTS,
                    Optional.of(recordsById.get(deathId).snapshot()), Optional.empty());
        }
        purgeEscrowCorrelationKeys(serverTick);
        if (escrowCorrelationKeys.contains(new EscrowKey(playerUuid, serverTick))) {
            return new CreateResult(PruneDecision.SKIPPED_ESCROW_CORRELATION, Optional.empty(), Optional.empty());
        }
        PruneDecision decision = pruneDecisionFor(playerUuid, State.EMPTY_DEATH, deathId);
        if (decision == PruneDecision.DUPLICATE_EXISTS || decision == PruneDecision.SKIPPED_ACTIVE_PROTECTED
                || decision == PruneDecision.SKIPPED_ESCROW_CORRELATION) {
            return new CreateResult(decision, Optional.empty(), Optional.empty());
        }
        Optional<UUID> evictedDeathId = applyPrune(playerUuid, State.EMPTY_DEATH, decision);
        MutableRecord record = new MutableRecord(deathId, playerUuid, worldName, x, y, z, cause, State.EMPTY_DEATH,
                Optional.empty(), diedAtMs, 0, 0);
        recordsById.put(deathId, record);
        return new CreateResult(decision, Optional.of(record.snapshot()), evictedDeathId);
    }

    public CreateResult createEmptyDeath(UUID deathId, UUID playerUuid, String worldName, double x, double y,
            double z, String cause, long diedAtMs) {
        // No tick supplied: DeathKeep correlation cannot be evaluated, so no suppression applies.
        return createEmptyDeath(deathId, playerUuid, worldName, x, y, z, cause, diedAtMs, Long.MIN_VALUE);
    }

    /**
     * Restores a persisted snapshot verbatim (startup recovery, B-242b): every field
     * (stack/item counts, tracked entities, state, escrow id, diedAtMs) is kept exactly
     * as persisted, for all five states, and no pruning is performed. If a record with
     * the same death id already exists, the existing snapshot is returned unchanged.
     */
    public synchronized DeathSnapshot restoreRecord(DeathSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        validateCommon(snapshot.worldName(), snapshot.x(), snapshot.y(), snapshot.z(), snapshot.diedAtMs());
        if (snapshot.totalStacks() < 0 || snapshot.remainingStacks() < 0 || snapshot.remainingItems() < 0
                || snapshot.recoveredStacks() < 0 || snapshot.lostStacks() < 0) {
            throw new IllegalArgumentException("snapshot counts must be >= 0: totalStacks=" + snapshot.totalStacks()
                    + ", remainingStacks=" + snapshot.remainingStacks()
                    + ", remainingItems=" + snapshot.remainingItems()
                    + ", recoveredStacks=" + snapshot.recoveredStacks() + ", lostStacks=" + snapshot.lostStacks());
        }
        MutableRecord existing = recordsById.get(snapshot.deathId());
        if (existing != null) {
            return existing.snapshot();
        }
        MutableRecord record = new MutableRecord(snapshot.deathId(), snapshot.playerUuid(), snapshot.worldName(),
                snapshot.x(), snapshot.y(), snapshot.z(), snapshot.cause(), snapshot.state(), snapshot.escrowId(),
                snapshot.diedAtMs(), snapshot.totalStacks(), snapshot.remainingItems());
        record.remainingStacks = snapshot.remainingStacks();
        record.recoveredStacks = snapshot.recoveredStacks();
        record.lostStacks = snapshot.lostStacks();
        record.trackedEntityIds.addAll(snapshot.trackedEntityIds());
        recordsById.put(snapshot.deathId(), record);
        return record.snapshot();
    }

    // ---- escrow transitions ----

    public synchronized Optional<DeathSnapshot> onEscrowDropped(UUID deathId, int droppedStacks, int droppedItems,
            Set<UUID> spawnedEntityIds) {
        Objects.requireNonNull(deathId, "deathId");
        Objects.requireNonNull(spawnedEntityIds, "spawnedEntityIds");
        if (droppedStacks < 0 || droppedItems < 0) {
            throw new IllegalArgumentException("dropped counts must be >= 0");
        }
        if (spawnedEntityIds.size() > droppedStacks) {
            throw new IllegalArgumentException("spawned entities (" + spawnedEntityIds.size()
                    + ") must not exceed droppedStacks (" + droppedStacks + ")");
        }
        MutableRecord record = recordsById.get(deathId);
        if (record == null || record.state != State.ESCROW_HELD) {
            return record == null ? Optional.empty() : Optional.of(record.snapshot());
        }
        // The portion not dropped was bought back: account it as recovered even when
        // nothing was dropped at all (droppedStacks == 0 -> terminal RECOVERED below).
        record.recoveredStacks = Math.max(0, record.totalStacks - droppedStacks);
        record.state = State.DROPPED_ON_GROUND;
        record.remainingStacks = droppedStacks;
        record.remainingItems = droppedItems;
        record.trackedEntityIds.addAll(spawnedEntityIds);
        evaluateTerminal(record);
        return Optional.of(record.snapshot());
    }

    public synchronized Optional<DeathSnapshot> onEscrowFullyRecovered(UUID deathId) {
        Objects.requireNonNull(deathId, "deathId");
        MutableRecord record = recordsById.get(deathId);
        if (record == null || record.state != State.ESCROW_HELD) {
            return record == null ? Optional.empty() : Optional.of(record.snapshot());
        }
        return onEscrowResolved(deathId, true);
    }

    /**
     * Terminally resolves an escrow-held death (R2-U-P1-1): fully recovered escrows
     * become {@code RECOVERED} with every stack accounted as recovered, while escrows
     * that can no longer be resolved (missing world, cancelled drop, ...) become
     * {@code LOST} with every not-yet-recovered stack accounted as lost. Missing
     * records and records not currently {@code ESCROW_HELD} resolve to empty.
     */
    public synchronized Optional<DeathSnapshot> onEscrowResolved(UUID deathId, boolean fullyRecovered) {
        Objects.requireNonNull(deathId, "deathId");
        MutableRecord record = recordsById.get(deathId);
        if (record == null || record.state != State.ESCROW_HELD) {
            return Optional.empty();
        }
        if (fullyRecovered) {
            record.state = State.RECOVERED;
            record.recoveredStacks = record.totalStacks;
        } else {
            record.state = State.LOST;
            record.lostStacks += Math.max(0, record.totalStacks - record.recoveredStacks);
        }
        record.remainingStacks = 0;
        record.remainingItems = 0;
        record.trackedEntityIds.clear();
        return Optional.of(record.snapshot());
    }

    /**
     * Manually finalizes an active death as recovered (R2-U-P1-1), e.g. when the owner
     * confirms in person that everything was retrieved. Any stacks still remaining are
     * credited as recovered (capped at {@code totalStacks}; for {@code ESCROW_HELD}
     * records {@code remainingStacks} normally equals {@code totalStacks}). The record
     * leaves the active set, so it no longer counts toward the 50-record protection
     * and later tracking events are ignored.
     */
    public synchronized Optional<DeathSnapshot> markManuallyRecovered(UUID deathId) {
        Objects.requireNonNull(deathId, "deathId");
        MutableRecord record = recordsById.get(deathId);
        if (record == null || !record.state.isActive()) {
            return Optional.empty();
        }
        record.recoveredStacks = Math.min(record.totalStacks,
                record.recoveredStacks + Math.max(0, record.remainingStacks));
        record.state = State.RECOVERED;
        record.remainingStacks = 0;
        record.remainingItems = 0;
        record.trackedEntityIds.clear();
        return Optional.of(record.snapshot());
    }

    // ---- ground item tracking ----

    public synchronized Optional<DeathSnapshot> onEntityPickup(UUID deathId, UUID entityId, UUID pickerUuid,
            UUID ownerUuid, int pickedItems, int remainingOnGround) {
        Objects.requireNonNull(deathId, "deathId");
        Objects.requireNonNull(entityId, "entityId");
        Objects.requireNonNull(pickerUuid, "pickerUuid");
        Objects.requireNonNull(ownerUuid, "ownerUuid");
        if (pickedItems < 0 || remainingOnGround < 0) {
            throw new IllegalArgumentException("pickup counts must be >= 0");
        }
        MutableRecord record = recordsById.get(deathId);
        if (record == null || record.state != State.DROPPED_ON_GROUND) {
            return record == null ? Optional.empty() : Optional.of(record.snapshot());
        }
        if (remainingOnGround > 0) {
            // Partial pickups from untracked / already-removed entities must not decrement.
            if (record.trackedEntityIds.contains(entityId)) {
                record.remainingItems = Math.max(0, record.remainingItems - pickedItems);
            }
            return Optional.of(record.snapshot());
        }
        if (record.trackedEntityIds.remove(entityId)) {
            record.remainingItems = Math.max(0, record.remainingItems - pickedItems);
            record.remainingStacks = Math.max(0, record.remainingStacks - 1);
            if (pickerUuid.equals(ownerUuid)) {
                record.recoveredStacks++;
            } else {
                record.lostStacks++;
            }
            evaluateTerminal(record);
        }
        return Optional.of(record.snapshot());
    }

    public synchronized Optional<DeathSnapshot> onHopperPickup(UUID deathId, UUID entityId, int movedItems,
            int remainingOnGround) {
        Objects.requireNonNull(deathId, "deathId");
        Objects.requireNonNull(entityId, "entityId");
        if (movedItems < 0 || remainingOnGround < 0) {
            throw new IllegalArgumentException("hopper counts must be >= 0");
        }
        MutableRecord record = recordsById.get(deathId);
        if (record == null || record.state != State.DROPPED_ON_GROUND) {
            return record == null ? Optional.empty() : Optional.of(record.snapshot());
        }
        if (remainingOnGround > 0) {
            if (record.trackedEntityIds.contains(entityId)) {
                record.remainingItems = Math.max(0, record.remainingItems - movedItems);
            }
            return Optional.of(record.snapshot());
        }
        if (record.trackedEntityIds.remove(entityId)) {
            record.remainingItems = Math.max(0, record.remainingItems - movedItems);
            record.remainingStacks = Math.max(0, record.remainingStacks - 1);
            record.lostStacks++;
            evaluateTerminal(record);
        }
        return Optional.of(record.snapshot());
    }

    public synchronized Optional<DeathSnapshot> onEntityRemoved(UUID deathId, UUID entityId, RemoveCause cause) {
        Objects.requireNonNull(deathId, "deathId");
        Objects.requireNonNull(entityId, "entityId");
        Objects.requireNonNull(cause, "cause");
        MutableRecord record = recordsById.get(deathId);
        if (record == null) {
            return Optional.empty();
        }
        if (cause == RemoveCause.UNLOAD || cause == RemoveCause.MERGE || cause == RemoveCause.PICKUP) {
            return Optional.of(record.snapshot());
        }
        if (record.state == State.DROPPED_ON_GROUND && record.trackedEntityIds.remove(entityId)) {
            record.remainingStacks = Math.max(0, record.remainingStacks - 1);
            record.lostStacks++;
            evaluateTerminal(record);
        }
        return Optional.of(record.snapshot());
    }

    /** Merge is allowed only when both sides carry the same non-empty death id. */
    public static boolean canMergeItems(Optional<UUID> deathA, Optional<UUID> deathB) {
        Objects.requireNonNull(deathA, "deathA");
        Objects.requireNonNull(deathB, "deathB");
        return deathA.isPresent() && deathB.isPresent() && deathA.get().equals(deathB.get());
    }

    /**
     * Confirmed same-death merge: the merged-away entity leaves the tracking set and
     * {@code remainingStacks} drops by one; {@code remainingItems} is unchanged because
     * the items still exist inside the surviving stack.
     */
    public synchronized Optional<DeathSnapshot> onEntityMerged(UUID deathId, UUID mergedAwayEntityId) {
        Objects.requireNonNull(deathId, "deathId");
        Objects.requireNonNull(mergedAwayEntityId, "mergedAwayEntityId");
        MutableRecord record = recordsById.get(deathId);
        if (record == null || record.state != State.DROPPED_ON_GROUND) {
            return record == null ? Optional.empty() : Optional.of(record.snapshot());
        }
        if (record.trackedEntityIds.remove(mergedAwayEntityId)) {
            record.remainingStacks = Math.max(0, record.remainingStacks - 1);
            evaluateTerminal(record);
        }
        return Optional.of(record.snapshot());
    }

    /**
     * Registers ground-item entities spawned for an already-created death (B-242b):
     * for a {@code DROPPED_ON_GROUND} record, the non-null ids are added to the tracking
     * set (idempotent) so later pickup/removal events decrement stacks exactly once.
     * Returns {@code Optional.empty()} when no such death id exists.
     */
    public synchronized Optional<DeathSnapshot> registerTrackedEntities(UUID deathId, Set<UUID> entityIds) {
        Objects.requireNonNull(deathId, "deathId");
        Objects.requireNonNull(entityIds, "entityIds");
        MutableRecord record = recordsById.get(deathId);
        if (record == null) {
            return Optional.empty();
        }
        if (record.state == State.DROPPED_ON_GROUND) {
            for (UUID entityId : entityIds) {
                if (entityId != null) {
                    record.trackedEntityIds.add(entityId);
                }
            }
        }
        return Optional.of(record.snapshot());
    }

    public synchronized boolean isTrackedEntity(UUID deathId, UUID entityId) {
        Objects.requireNonNull(deathId, "deathId");
        Objects.requireNonNull(entityId, "entityId");
        MutableRecord record = recordsById.get(deathId);
        return record != null && record.trackedEntityIds.contains(entityId);
    }

    private void evaluateTerminal(MutableRecord record) {
        if (record.state != State.DROPPED_ON_GROUND || record.remainingStacks != 0) {
            return;
        }
        // No stacks remain on the ground, so no items can remain either.
        record.remainingItems = 0;
        if (record.lostStacks > 0) {
            // Covers both total loss and partial recovery + partial loss;
            // recovered/lost counts are retained for the UI breakdown.
            record.state = State.LOST;
        } else if (record.recoveredStacks > 0) {
            record.state = State.RECOVERED;
        }
    }

    // ---- escrow correlation key retention ----

    private void registerEscrowCorrelationKey(UUID playerUuid, long serverTick) {
        purgeEscrowCorrelationKeys(serverTick);
        escrowCorrelationKeys.add(new EscrowKey(playerUuid, serverTick));
        // Hard cap: evict eldest (insertion-order) keys until within the limit.
        while (escrowCorrelationKeys.size() > MAX_ESCROW_CORRELATION_KEYS) {
            var it = escrowCorrelationKeys.iterator();
            it.next();
            it.remove();
        }
    }

    /**
     * Drops correlation keys strictly older than {@link #ESCROW_CORRELATION_TTL_TICKS} ticks
     * relative to {@code currentTick} (age &gt; 200 ticks). The no-tick overload passes
     * {@code Long.MIN_VALUE}; purging is skipped then to avoid subtraction overflow.
     */
    private void purgeEscrowCorrelationKeys(long currentTick) {
        if (currentTick == Long.MIN_VALUE) {
            return;
        }
        escrowCorrelationKeys.removeIf(key -> currentTick - key.serverTick() > ESCROW_CORRELATION_TTL_TICKS);
    }

    /** Visible for tests/operations: number of retained DeathKeep correlation keys. */
    public synchronized int escrowCorrelationKeyCount() {
        return escrowCorrelationKeys.size();
    }

    // ---- queries ----

    public synchronized Optional<DeathSnapshot> get(UUID deathId) {
        Objects.requireNonNull(deathId, "deathId");
        MutableRecord record = recordsById.get(deathId);
        return record == null ? Optional.empty() : Optional.of(record.snapshot());
    }

    public synchronized List<DeathSnapshot> recordsOf(UUID playerUuid) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        List<DeathSnapshot> out = new ArrayList<>();
        for (MutableRecord record : recordsById.values()) {
            if (record.playerUuid.equals(playerUuid)) {
                out.add(record.snapshot());
            }
        }
        out.sort(Comparator.comparingLong(DeathSnapshot::diedAtMs).thenComparing(s -> s.deathId().toString()));
        return List.copyOf(out);
    }

    public synchronized int size() {
        return recordsById.size();
    }

    public synchronized int sizeOf(UUID playerUuid) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        int n = 0;
        for (MutableRecord record : recordsById.values()) {
            if (record.playerUuid.equals(playerUuid)) {
                n++;
            }
        }
        return n;
    }

    // ---- 50-record protection pruning (per player) ----

    private PruneDecision pruneDecisionFor(UUID playerUuid, State newState, UUID newDeathId) {
        if (newDeathId != null && recordsById.containsKey(newDeathId)) {
            return PruneDecision.DUPLICATE_EXISTS;
        }
        List<MutableRecord> mine = new ArrayList<>();
        for (MutableRecord record : recordsById.values()) {
            if (record.playerUuid.equals(playerUuid)) {
                mine.add(record);
            }
        }
        if (mine.size() < MapProtocolConstants.MAX_DEATH_RECORDS) {
            return PruneDecision.ADDED;
        }
        boolean anyInactive = mine.stream().anyMatch(r -> !r.state.isActive());
        if (anyInactive) {
            return PruneDecision.ADDED_AFTER_PRUNING_INACTIVE;
        }
        // All 50 are active.
        return newState.isActive()
                ? PruneDecision.ADDED_AFTER_EVICTING_OLDEST_ACTIVE
                : PruneDecision.SKIPPED_ACTIVE_PROTECTED;
    }

    /** Evicts the prune victim for {@code decision} and returns its death id, if any. */
    private Optional<UUID> applyPrune(UUID playerUuid, State newState, PruneDecision decision) {
        switch (decision) {
            case ADDED, DUPLICATE_EXISTS, SKIPPED_ACTIVE_PROTECTED, SKIPPED_ESCROW_CORRELATION -> {
                return Optional.empty();
            }
            case ADDED_AFTER_PRUNING_INACTIVE -> {
                MutableRecord victim = oldestInactive(playerUuid);
                if (victim != null) {
                    recordsById.remove(victim.deathId);
                    return Optional.of(victim.deathId);
                }
                return Optional.empty();
            }
            case ADDED_AFTER_EVICTING_OLDEST_ACTIVE -> {
                MutableRecord victim = oldestActive(playerUuid);
                if (victim != null) {
                    recordsById.remove(victim.deathId);
                    return Optional.of(victim.deathId);
                }
                return Optional.empty();
            }
        }
        return Optional.empty();
    }

    private MutableRecord oldestInactive(UUID playerUuid) {
        // Priority EMPTY_DEATH -> RECOVERED -> LOST, oldest diedAtMs first within a priority.
        for (State priority : List.of(State.EMPTY_DEATH, State.RECOVERED, State.LOST)) {
            MutableRecord best = null;
            for (MutableRecord record : recordsById.values()) {
                if (!record.playerUuid.equals(playerUuid) || record.state != priority) {
                    continue;
                }
                if (best == null || record.diedAtMs < best.diedAtMs
                        || (record.diedAtMs == best.diedAtMs
                                && record.deathId.toString().compareTo(best.deathId.toString()) < 0)) {
                    best = record;
                }
            }
            if (best != null) {
                return best;
            }
        }
        return null;
    }

    private MutableRecord oldestActive(UUID playerUuid) {
        MutableRecord best = null;
        for (MutableRecord record : recordsById.values()) {
            if (!record.playerUuid.equals(playerUuid) || !record.state.isActive()) {
                continue;
            }
            if (best == null || record.diedAtMs < best.diedAtMs
                    || (record.diedAtMs == best.diedAtMs
                            && record.deathId.toString().compareTo(best.deathId.toString()) < 0)) {
                best = record;
            }
        }
        return best;
    }

    private static void validateCommon(String worldName, double x, double y, double z, long diedAtMs) {
        Objects.requireNonNull(worldName, "worldName");
        MapProtocolConstants.requireFinite(x, "death x");
        MapProtocolConstants.requireFinite(y, "death y");
        MapProtocolConstants.requireFinite(z, "death z");
        if (diedAtMs < 0) {
            throw new IllegalArgumentException("diedAtMs must be >= 0: " + diedAtMs);
        }
    }

    private static void validateCommon(UUID deathId, UUID playerUuid, String worldName, double x, double y,
            double z, String cause) {
        Objects.requireNonNull(deathId, "deathId");
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(worldName, "worldName");
        Objects.requireNonNull(cause, "cause");
        MapProtocolConstants.requireFinite(x, "death x");
        MapProtocolConstants.requireFinite(y, "death y");
        MapProtocolConstants.requireFinite(z, "death z");
    }
}
