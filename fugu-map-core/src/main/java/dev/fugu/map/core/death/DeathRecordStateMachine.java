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

    public record CreateResult(PruneDecision decision, Optional<DeathSnapshot> snapshot) {
        public CreateResult {
            Objects.requireNonNull(decision, "decision");
            Objects.requireNonNull(snapshot, "snapshot");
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
            return new CreateResult(decision, Optional.of(recordsById.get(deathId).snapshot()));
        }
        if (!applyPrune(playerUuid, State.DROPPED_ON_GROUND, decision)) {
            return new CreateResult(decision, Optional.empty());
        }
        MutableRecord record = new MutableRecord(deathId, playerUuid, worldName, x, y, z, cause,
                State.DROPPED_ON_GROUND, Optional.empty(), diedAtMs, totalStacks, remainingItems);
        record.trackedEntityIds.addAll(trackedEntityIds);
        recordsById.put(deathId, record);
        return new CreateResult(decision, Optional.of(record.snapshot()));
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
            return new CreateResult(decision, Optional.of(recordsById.get(deathId).snapshot()));
        }
        if (!applyPrune(playerUuid, State.ESCROW_HELD, decision)) {
            return new CreateResult(decision, Optional.empty());
        }
        MutableRecord record = new MutableRecord(deathId, playerUuid, worldName, x, y, z, cause, State.ESCROW_HELD,
                Optional.of(escrowId), diedAtMs, totalStacks, totalItems);
        recordsById.put(deathId, record);
        registerEscrowCorrelationKey(playerUuid, serverTick);
        return new CreateResult(decision, Optional.of(record.snapshot()));
    }

    public synchronized CreateResult createEmptyDeath(UUID deathId, UUID playerUuid, String worldName, double x,
            double y, double z, String cause, long diedAtMs, long serverTick) {
        validateCommon(deathId, playerUuid, worldName, x, y, z, cause);
        if (recordsById.containsKey(deathId)) {
            return new CreateResult(PruneDecision.DUPLICATE_EXISTS,
                    Optional.of(recordsById.get(deathId).snapshot()));
        }
        purgeEscrowCorrelationKeys(serverTick);
        if (escrowCorrelationKeys.contains(new EscrowKey(playerUuid, serverTick))) {
            return new CreateResult(PruneDecision.SKIPPED_ESCROW_CORRELATION, Optional.empty());
        }
        PruneDecision decision = pruneDecisionFor(playerUuid, State.EMPTY_DEATH, deathId);
        if (!applyPrune(playerUuid, State.EMPTY_DEATH, decision)) {
            return new CreateResult(decision, Optional.empty());
        }
        MutableRecord record = new MutableRecord(deathId, playerUuid, worldName, x, y, z, cause, State.EMPTY_DEATH,
                Optional.empty(), diedAtMs, 0, 0);
        recordsById.put(deathId, record);
        return new CreateResult(decision, Optional.of(record.snapshot()));
    }

    public CreateResult createEmptyDeath(UUID deathId, UUID playerUuid, String worldName, double x, double y,
            double z, String cause, long diedAtMs) {
        // No tick supplied: DeathKeep correlation cannot be evaluated, so no suppression applies.
        return createEmptyDeath(deathId, playerUuid, worldName, x, y, z, cause, diedAtMs, Long.MIN_VALUE);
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
        record.recoveredStacks = record.remainingStacks;
        record.remainingStacks = 0;
        record.remainingItems = 0;
        record.state = State.RECOVERED;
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

    private boolean applyPrune(UUID playerUuid, State newState, PruneDecision decision) {
        switch (decision) {
            case ADDED -> {
                return true;
            }
            case DUPLICATE_EXISTS, SKIPPED_ACTIVE_PROTECTED, SKIPPED_ESCROW_CORRELATION -> {
                return false;
            }
            case ADDED_AFTER_PRUNING_INACTIVE -> {
                MutableRecord victim = oldestInactive(playerUuid);
                if (victim != null) {
                    recordsById.remove(victim.deathId);
                }
                return true;
            }
            case ADDED_AFTER_EVICTING_OLDEST_ACTIVE -> {
                MutableRecord victim = oldestActive(playerUuid);
                if (victim != null) {
                    recordsById.remove(victim.deathId);
                }
                return true;
            }
        }
        return false;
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
