package dev.fugu.map.core.death;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.map.core.death.DeathRecordStateMachine.CreateResult;
import dev.fugu.map.core.death.DeathRecordStateMachine.DeathSnapshot;
import dev.fugu.map.core.death.DeathRecordStateMachine.PruneDecision;
import dev.fugu.map.core.death.DeathRecordStateMachine.RemoveCause;
import dev.fugu.map.core.death.DeathRecordStateMachine.State;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DeathRecordStateMachineTest {
    private static UUID uuid(int n) {
        return UUID.fromString(String.format("00000000-0000-0000-0000-%012d", n));
    }

    private static final UUID PLAYER = uuid(1);
    private static final UUID OTHER_PLAYER = uuid(2);
    private static final UUID MOB = uuid(3);

    private DeathSnapshot dropped(DeathRecordStateMachine m, int deathN, int stacks, int items,
            Set<UUID> entities, long diedAt) {
        CreateResult r = m.createDropped(uuid(1000 + deathN), PLAYER, "world", 1, 64, 2, "fall", diedAt,
                stacks, items, entities);
        return r.snapshot().orElseThrow();
    }

    @Test
    void partialOwnerPickupOnlyReducesItems() {
        DeathRecordStateMachine m = new DeathRecordStateMachine();
        UUID e1 = uuid(11);
        UUID e2 = uuid(12);
        DeathSnapshot s = dropped(m, 1, 2, 32, Set.of(e1, e2), 100L);
        UUID id = s.deathId();
        DeathSnapshot after = m.onEntityPickup(id, e1, PLAYER, PLAYER, 10, 5).orElseThrow();
        assertEquals(22, after.remainingItems());
        assertEquals(2, after.remainingStacks());
        assertEquals(0, after.recoveredStacks());
        assertTrue(after.trackedEntityIds().contains(e1));
        assertEquals(State.DROPPED_ON_GROUND, after.state());
    }

    @Test
    void fullOwnerPickupRecoversAndIsIdempotent() {
        DeathRecordStateMachine m = new DeathRecordStateMachine();
        UUID e1 = uuid(11);
        UUID e2 = uuid(12);
        DeathSnapshot s = dropped(m, 1, 2, 32, Set.of(e1, e2), 100L);
        UUID id = s.deathId();
        DeathSnapshot a1 = m.onEntityPickup(id, e1, PLAYER, PLAYER, 16, 0).orElseThrow();
        assertEquals(1, a1.remainingStacks());
        assertEquals(1, a1.recoveredStacks());
        assertEquals(16, a1.remainingItems());
        assertFalse(a1.trackedEntityIds().contains(e1));
        // Duplicate delivery of the same full-pickup event must not double-count.
        DeathSnapshot dup = m.onEntityPickup(id, e1, PLAYER, PLAYER, 16, 0).orElseThrow();
        assertEquals(1, dup.remainingStacks());
        assertEquals(1, dup.recoveredStacks());
        assertEquals(16, dup.remainingItems());
        DeathSnapshot a2 = m.onEntityPickup(id, e2, PLAYER, PLAYER, 16, 0).orElseThrow();
        assertEquals(0, a2.remainingStacks());
        assertEquals(2, a2.recoveredStacks());
        assertEquals(0, a2.lostStacks());
        assertEquals(State.RECOVERED, a2.state());
    }

    @Test
    void otherAndMobPickupCountsAsLost() {
        DeathRecordStateMachine m = new DeathRecordStateMachine();
        UUID e1 = uuid(11);
        DeathSnapshot s = dropped(m, 1, 1, 16, Set.of(e1), 100L);
        DeathSnapshot after = m.onEntityPickup(s.deathId(), e1, OTHER_PLAYER, PLAYER, 16, 0).orElseThrow();
        assertEquals(1, after.lostStacks());
        assertEquals(0, after.recoveredStacks());
        assertEquals(State.LOST, after.state());

        DeathRecordStateMachine m2 = new DeathRecordStateMachine();
        DeathSnapshot s2 = dropped(m2, 2, 1, 16, Set.of(e1), 100L);
        DeathSnapshot after2 = m2.onEntityPickup(s2.deathId(), e1, MOB, PLAYER, 16, 0).orElseThrow();
        assertEquals(State.LOST, after2.state());
        assertEquals(1, after2.lostStacks());
    }

    @Test
    void partialRecoveryPlusPartialLossIsLostWithBreakdown() {
        DeathRecordStateMachine m = new DeathRecordStateMachine();
        UUID e1 = uuid(11);
        UUID e2 = uuid(12);
        DeathSnapshot s = dropped(m, 1, 2, 32, Set.of(e1, e2), 100L);
        m.onEntityPickup(s.deathId(), e1, PLAYER, PLAYER, 16, 0);
        DeathSnapshot end = m.onEntityPickup(s.deathId(), e2, OTHER_PLAYER, PLAYER, 16, 0).orElseThrow();
        assertEquals(State.LOST, end.state());
        assertEquals(1, end.recoveredStacks());
        assertEquals(1, end.lostStacks());
        assertEquals(0, end.remainingStacks());
    }

    @Test
    void hopperPartialAndFull() {
        DeathRecordStateMachine m = new DeathRecordStateMachine();
        UUID e1 = uuid(11);
        UUID e2 = uuid(12);
        DeathSnapshot s = dropped(m, 1, 2, 32, Set.of(e1, e2), 100L);
        DeathSnapshot partial = m.onHopperPickup(s.deathId(), e1, 4, 12).orElseThrow();
        assertEquals(28, partial.remainingItems());
        assertEquals(2, partial.remainingStacks());
        assertTrue(partial.trackedEntityIds().contains(e1));
        DeathSnapshot full = m.onHopperPickup(s.deathId(), e1, 12, 0).orElseThrow();
        assertEquals(1, full.remainingStacks());
        assertEquals(1, full.lostStacks());
        assertEquals(0, full.recoveredStacks());
        // duplicate full hopper event is a no-op
        DeathSnapshot dup = m.onHopperPickup(s.deathId(), e1, 12, 0).orElseThrow();
        assertEquals(full, dup);
    }

    @Test
    void entityRemovedIgnoresUnloadMergePickupButCountsOthers() {
        DeathRecordStateMachine m = new DeathRecordStateMachine();
        UUID e1 = uuid(11);
        UUID e2 = uuid(12);
        UUID e3 = uuid(13);
        DeathSnapshot s = dropped(m, 1, 3, 48, Set.of(e1, e2, e3), 100L);
        UUID id = s.deathId();
        for (RemoveCause cause : new RemoveCause[] { RemoveCause.UNLOAD, RemoveCause.MERGE, RemoveCause.PICKUP }) {
            DeathSnapshot after = m.onEntityRemoved(id, e1, cause).orElseThrow();
            assertEquals(3, after.remainingStacks(), cause.name());
            assertEquals(0, after.lostStacks(), cause.name());
            assertTrue(after.trackedEntityIds().contains(e1), cause.name());
        }
        DeathSnapshot despawned = m.onEntityRemoved(id, e1, RemoveCause.DESPAWN).orElseThrow();
        assertEquals(2, despawned.remainingStacks());
        assertEquals(1, despawned.lostStacks());
        assertFalse(despawned.trackedEntityIds().contains(e1));
        // second removal of same entity is idempotent
        assertEquals(despawned, m.onEntityRemoved(id, e1, RemoveCause.VOID).orElseThrow());
    }

    @Test
    void mergeRules() {
        assertTrue(DeathRecordStateMachine.canMergeItems(Optional.of(uuid(5)), Optional.of(uuid(5))));
        assertFalse(DeathRecordStateMachine.canMergeItems(Optional.of(uuid(5)), Optional.of(uuid(6))));
        assertFalse(DeathRecordStateMachine.canMergeItems(Optional.empty(), Optional.of(uuid(5))));
        assertFalse(DeathRecordStateMachine.canMergeItems(Optional.empty(), Optional.empty()));

        DeathRecordStateMachine m = new DeathRecordStateMachine();
        UUID e1 = uuid(11);
        UUID e2 = uuid(12);
        DeathSnapshot s = dropped(m, 1, 2, 32, Set.of(e1, e2), 100L);
        DeathSnapshot merged = m.onEntityMerged(s.deathId(), e2).orElseThrow();
        assertEquals(1, merged.remainingStacks());
        assertEquals(32, merged.remainingItems(), "merged items still exist in survivor stack");
        assertEquals(0, merged.lostStacks());
        assertEquals(0, merged.recoveredStacks());
        assertEquals(State.DROPPED_ON_GROUND, merged.state());
        assertEquals(merged, m.onEntityMerged(s.deathId(), e2).orElseThrow());
    }

    @Test
    void escrowCorrelationSuppressesEmptyDeathSameTick() {
        DeathRecordStateMachine m = new DeathRecordStateMachine();
        CreateResult escrow = m.createEscrow(uuid(2001), PLAYER, "world", 1, 64, 2, "lava", 100L, 777L,
                uuid(3001), 2, 20);
        assertEquals(PruneDecision.ADDED, escrow.decision());
        assertEquals(State.ESCROW_HELD, escrow.snapshot().orElseThrow().state());

        CreateResult dup = m.createEmptyDeath(uuid(2002), PLAYER, "world", 1, 64, 2, "lava", 100L, 777L);
        assertEquals(PruneDecision.SKIPPED_ESCROW_CORRELATION, dup.decision());
        assertTrue(dup.snapshot().isEmpty());
        assertEquals(1, m.sizeOf(PLAYER));

        CreateResult empty = m.createEmptyDeath(uuid(2002), PLAYER, "world", 1, 64, 2, "lava", 100L, 778L);
        assertEquals(PruneDecision.ADDED, empty.decision());
        assertEquals(State.EMPTY_DEATH, empty.snapshot().orElseThrow().state());
        assertEquals(0, empty.snapshot().orElseThrow().totalStacks());
    }

    @Test
    void escrowDroppedTransitionAndFullyRecovered() {
        DeathRecordStateMachine m = new DeathRecordStateMachine();
        m.createEscrow(uuid(2001), PLAYER, "world", 1, 64, 2, "lava", 100L, 5L, uuid(3001), 2, 20);
        UUID e1 = uuid(11);
        UUID e2 = uuid(12);
        DeathSnapshot droppedNow = m.onEscrowDropped(uuid(2001), 2, 20, Set.of(e1, e2)).orElseThrow();
        assertEquals(State.DROPPED_ON_GROUND, droppedNow.state());
        assertEquals(Set.of(e1, e2), droppedNow.trackedEntityIds());
        // repeated escrow-drop event is a no-op once not ESCROW_HELD
        assertEquals(droppedNow, m.onEscrowDropped(uuid(2001), 2, 20, Set.of(e1)).orElseThrow());

        DeathRecordStateMachine m2 = new DeathRecordStateMachine();
        m2.createEscrow(uuid(2001), PLAYER, "world", 1, 64, 2, "lava", 100L, 5L, uuid(3001), 3, 30);
        DeathSnapshot recovered = m2.onEscrowFullyRecovered(uuid(2001)).orElseThrow();
        assertEquals(State.RECOVERED, recovered.state());
        assertEquals(3, recovered.recoveredStacks());
        assertEquals(0, recovered.remainingStacks());
    }

    @Test
    void eventsOnWrongStateAreIgnored() {
        DeathRecordStateMachine m = new DeathRecordStateMachine();
        m.createEscrow(uuid(2001), PLAYER, "world", 1, 64, 2, "lava", 100L, 5L, uuid(3001), 1, 10);
        DeathSnapshot s = m.onEntityPickup(uuid(2001), uuid(11), PLAYER, PLAYER, 10, 0).orElseThrow();
        assertEquals(State.ESCROW_HELD, s.state());
        assertEquals(1, s.remainingStacks());
        assertTrue(m.get(uuid(9999)).isEmpty());
        assertTrue(m.onEntityPickup(uuid(9999), uuid(11), PLAYER, PLAYER, 1, 0).isEmpty());
    }

    @Test
    void duplicateDeathIdRejected() {
        DeathRecordStateMachine m = new DeathRecordStateMachine();
        DeathSnapshot first = dropped(m, 1, 1, 16, Set.of(uuid(11)), 100L);
        CreateResult second = m.createDropped(first.deathId(), PLAYER, "world", 9, 9, 9, "other", 200L, 1, 1,
                Set.of(uuid(12)));
        assertEquals(PruneDecision.DUPLICATE_EXISTS, second.decision());
        assertEquals(100L, second.snapshot().orElseThrow().diedAtMs());
        assertEquals(1, m.sizeOf(PLAYER));
    }

    private void fillActive(DeathRecordStateMachine m, int count, long startAtMs) {
        for (int i = 0; i < count; i++) {
            CreateResult r = m.createDropped(uuid(5000 + i), PLAYER, "world", 0, 64, 0, "fall",
                    startAtMs + i, 1, 1, Set.of(uuid(9000 + i)));
            assertTrue(r.recorded(), "fill active " + i);
        }
    }

    @Test
    void pruningPrefersEmptyThenRecoveredThenLost() {
        DeathRecordStateMachine m = new DeathRecordStateMachine();
        fillActive(m, 47, 1000L); // diedAt 1000..1046, all active
        // LOST record, diedAt 10 (oldest overall but lowest priority)
        DeathSnapshot lost = dropped(m, 101, 1, 1, Set.of(uuid(11)), 10L);
        m.onEntityPickup(lost.deathId(), uuid(11), OTHER_PLAYER, PLAYER, 1, 0);
        assertEquals(State.LOST, m.get(lost.deathId()).orElseThrow().state());
        // RECOVERED record, diedAt 20
        DeathSnapshot rec = dropped(m, 102, 1, 1, Set.of(uuid(12)), 20L);
        m.onEntityPickup(rec.deathId(), uuid(12), PLAYER, PLAYER, 1, 0);
        // EMPTY_DEATH record, diedAt 30 (newest inactive, highest priority)
        CreateResult empty = m.createEmptyDeath(uuid(1202), PLAYER, "world", 0, 64, 0, "fall", 30L);
        assertTrue(empty.recorded());
        assertEquals(50, m.sizeOf(PLAYER));

        CreateResult added = m.createDropped(uuid(1103), PLAYER, "world", 0, 64, 0, "fall", 5000L, 1, 1,
                Set.of(uuid(99)));
        assertEquals(PruneDecision.ADDED_AFTER_PRUNING_INACTIVE, added.decision());
        assertTrue(m.get(uuid(1202)).isEmpty(), "EMPTY_DEATH pruned first despite newer diedAt");
        assertTrue(m.get(rec.deathId()).isPresent());
        assertTrue(m.get(lost.deathId()).isPresent());
        assertEquals(50, m.sizeOf(PLAYER));

        CreateResult added2 = m.createDropped(uuid(1104), PLAYER, "world", 0, 64, 0, "fall", 5001L, 1, 1,
                Set.of(uuid(98)));
        assertEquals(PruneDecision.ADDED_AFTER_PRUNING_INACTIVE, added2.decision());
        assertTrue(m.get(rec.deathId()).isEmpty(), "RECOVERED pruned second");
        assertTrue(m.get(lost.deathId()).isPresent());

        CreateResult added3 = m.createDropped(uuid(1105), PLAYER, "world", 0, 64, 0, "fall", 5002L, 1, 1,
                Set.of(uuid(97)));
        assertTrue(m.get(lost.deathId()).isEmpty(), "LOST pruned third");
        assertEquals(50, m.sizeOf(PLAYER));
    }

    @Test
    void fiftyActiveProtectsAgainstEmptyButEvictsOldestForActive() {
        DeathRecordStateMachine m = new DeathRecordStateMachine();
        fillActive(m, 50, 1000L); // oldest uuid(5000) diedAt 1000
        assertEquals(50, m.sizeOf(PLAYER));

        CreateResult empty = m.createEmptyDeath(uuid(6001), PLAYER, "world", 0, 64, 0, "fall", 9999L, 4242L);
        assertEquals(PruneDecision.SKIPPED_ACTIVE_PROTECTED, empty.decision());
        assertTrue(empty.snapshot().isEmpty());
        assertEquals(50, m.sizeOf(PLAYER));
        for (int i = 0; i < 50; i++) {
            assertTrue(m.get(uuid(5000 + i)).isPresent(), "active record " + i + " must be protected");
        }

        CreateResult active = m.createDropped(uuid(6002), PLAYER, "world", 0, 64, 0, "fall", 10000L, 1, 1,
                Set.of(uuid(97)));
        assertEquals(PruneDecision.ADDED_AFTER_EVICTING_OLDEST_ACTIVE, active.decision());
        assertTrue(m.get(uuid(5000)).isEmpty(), "oldest active evicted");
        assertTrue(m.get(uuid(6002)).isPresent());
        assertEquals(50, m.sizeOf(PLAYER));
    }

    @Test
    void pruningIsPerPlayer() {
        DeathRecordStateMachine m = new DeathRecordStateMachine();
        fillActive(m, 50, 1000L);
        CreateResult otherEmpty = m.createEmptyDeath(uuid(7001), OTHER_PLAYER, "world", 0, 64, 0, "fall", 1L);
        assertEquals(PruneDecision.ADDED, otherEmpty.decision());
        assertEquals(50, m.sizeOf(PLAYER));
        assertEquals(1, m.sizeOf(OTHER_PLAYER));
    }

    @Test
    void recordsOfSortedByDiedAt() {
        DeathRecordStateMachine m = new DeathRecordStateMachine();
        dropped(m, 1, 1, 1, Set.of(uuid(11)), 300L);
        dropped(m, 2, 1, 1, Set.of(uuid(12)), 100L);
        dropped(m, 3, 1, 1, Set.of(uuid(13)), 200L);
        var records = m.recordsOf(PLAYER);
        assertEquals(100L, records.get(0).diedAtMs());
        assertEquals(200L, records.get(1).diedAtMs());
        assertEquals(300L, records.get(2).diedAtMs());
    }

    @Test
    void partialPickupFromUntrackedEntityDoesNotDecrement() {
        // P1-7 regression: partial pickups only count when the entity is tracked.
        DeathRecordStateMachine m = new DeathRecordStateMachine();
        UUID e1 = uuid(11);
        DeathSnapshot s = dropped(m, 1, 2, 32, Set.of(e1, uuid(12)), 100L);
        UUID id = s.deathId();

        DeathSnapshot untracked = m.onEntityPickup(id, uuid(99), PLAYER, PLAYER, 10, 5).orElseThrow();
        assertEquals(32, untracked.remainingItems());
        DeathSnapshot untrackedHopper = m.onHopperPickup(id, uuid(99), 10, 5).orElseThrow();
        assertEquals(32, untrackedHopper.remainingItems());

        // Tracked partial still decrements, then a full pickup removes the entity;
        // a later partial event for the removed entity must be a no-op.
        assertEquals(22, m.onEntityPickup(id, e1, PLAYER, PLAYER, 10, 5).orElseThrow().remainingItems());
        DeathSnapshot afterFull = m.onEntityPickup(id, e1, PLAYER, PLAYER, 6, 0).orElseThrow();
        assertEquals(16, afterFull.remainingItems());
        DeathSnapshot afterRemoved = m.onEntityPickup(id, e1, PLAYER, PLAYER, 4, 3).orElseThrow();
        assertEquals(16, afterRemoved.remainingItems());
        assertEquals(1, afterRemoved.recoveredStacks());
    }

    @Test
    void terminalStatesZeroRemainingItems() {
        // P1-7 regression: reaching remainingStacks == 0 must zero remainingItems.
        DeathRecordStateMachine m = new DeathRecordStateMachine();
        UUID e1 = uuid(11);
        DeathSnapshot s = dropped(m, 1, 1, 16, Set.of(e1), 100L);
        // Full pickup with a smaller pickedItems than tracked remainingItems (desync guard):
        DeathSnapshot end = m.onEntityPickup(s.deathId(), e1, PLAYER, PLAYER, 3, 0).orElseThrow();
        assertEquals(0, end.remainingStacks());
        assertEquals(0, end.remainingItems());
        assertEquals(State.RECOVERED, end.state());

        DeathRecordStateMachine m2 = new DeathRecordStateMachine();
        DeathSnapshot s2 = dropped(m2, 2, 1, 16, Set.of(e1), 100L);
        DeathSnapshot lost = m2.onEntityRemoved(s2.deathId(), e1, RemoveCause.DESPAWN).orElseThrow();
        assertEquals(0, lost.remainingItems());
        assertEquals(State.LOST, lost.state());
    }

    @Test
    void escrowDroppedValidationAndRecoveredAccounting() {
        // P1-7 regression: spawned entities must not exceed dropped stacks.
        DeathRecordStateMachine m = new DeathRecordStateMachine();
        m.createEscrow(uuid(2001), PLAYER, "world", 1, 64, 2, "lava", 100L, 5L, uuid(3001), 3, 30);
        assertThrows(IllegalArgumentException.class,
                () -> m.onEscrowDropped(uuid(2001), 1, 10, Set.of(uuid(11), uuid(12))));

        // Bought-back portion is accounted as recovered: total 3, dropped 1 -> recovered 2.
        DeathSnapshot droppedNow = m.onEscrowDropped(uuid(2001), 1, 10, Set.of(uuid(11))).orElseThrow();
        assertEquals(State.DROPPED_ON_GROUND, droppedNow.state());
        assertEquals(2, droppedNow.recoveredStacks());
        DeathSnapshot end = m.onEntityPickup(uuid(2001), uuid(11), PLAYER, PLAYER, 10, 0).orElseThrow();
        assertEquals(State.RECOVERED, end.state());
        assertEquals(3, end.recoveredStacks());
        assertEquals(0, end.lostStacks());

        // droppedStacks == 0 still runs terminal evaluation -> RECOVERED with all recovered.
        DeathRecordStateMachine m2 = new DeathRecordStateMachine();
        m2.createEscrow(uuid(2002), PLAYER, "world", 1, 64, 2, "lava", 100L, 5L, uuid(3002), 2, 20);
        DeathSnapshot allRecovered = m2.onEscrowDropped(uuid(2002), 0, 0, Set.of()).orElseThrow();
        assertEquals(State.RECOVERED, allRecovered.state());
        assertEquals(2, allRecovered.recoveredStacks());
        assertEquals(0, allRecovered.remainingStacks());
        assertEquals(0, allRecovered.remainingItems());
    }

    @Test
    void escrowCorrelationKeysPurgeByAgeAndCap() {
        // P2-11 regression: keys older than 200 ticks are purged.
        DeathRecordStateMachine m = new DeathRecordStateMachine();
        m.createEscrow(uuid(2001), PLAYER, "world", 1, 64, 2, "lava", 100L, 0L, uuid(3001), 1, 10);
        assertEquals(1, m.escrowCorrelationKeyCount());
        // Age exactly 200 ticks is retained: registering another key at tick 200
        // does not purge the tick-0 key, so the same-tick empty death is suppressed.
        m.createEscrow(uuid(2003), OTHER_PLAYER, "world", 1, 64, 2, "lava", 100L, 200L, uuid(3003), 1, 10);
        assertEquals(2, m.escrowCorrelationKeyCount());
        assertEquals(PruneDecision.SKIPPED_ESCROW_CORRELATION,
                m.createEmptyDeath(uuid(2002), PLAYER, "world", 1, 64, 2, "lava", 100L, 0L).decision());
        // At tick 201 the tick-0 key is older than 200 ticks and gets purged.
        m.createEscrow(uuid(2004), OTHER_PLAYER, "world", 1, 64, 2, "lava", 100L, 201L, uuid(3004), 1, 10);
        assertEquals(PruneDecision.ADDED,
                m.createEmptyDeath(uuid(2002), PLAYER, "world", 1, 64, 2, "lava", 100L, 0L).decision());

        // Cap: 4,096 eldest keys evicted when exceeding the limit (same tick, no age purge).
        DeathRecordStateMachine capped = new DeathRecordStateMachine();
        for (int i = 0; i <= DeathRecordStateMachine.MAX_ESCROW_CORRELATION_KEYS; i++) {
            UUID p = UUID.randomUUID();
            CreateResult r = capped.createEscrow(uuid(9000 + i), p, "world", 0, 64, 0, "x", 0L, 50L,
                    UUID.randomUUID(), 1, 1);
            assertTrue(r.recorded(), "cap fill " + i);
        }
        assertEquals(DeathRecordStateMachine.MAX_ESCROW_CORRELATION_KEYS, capped.escrowCorrelationKeyCount());
    }

    @Test
    void createResultEvictedDeathIdForInactiveActiveAndEmptyPruning() {
        // B-242b U-P1-04: evicted id is reported; 2-arg constructor stays compatible.
        CreateResult compat = new CreateResult(PruneDecision.ADDED, Optional.empty());
        assertEquals(Optional.empty(), compat.evictedDeathId());
        assertThrows(NullPointerException.class,
                () -> new CreateResult(PruneDecision.ADDED, Optional.empty(), null));

        DeathRecordStateMachine m = new DeathRecordStateMachine();
        CreateResult plain = m.createDropped(uuid(1001), PLAYER, "world", 0, 64, 0, "fall", 1L, 1, 1,
                Set.of(uuid(11)));
        assertEquals(PruneDecision.ADDED, plain.decision());
        assertEquals(Optional.empty(), plain.evictedDeathId(), "ADDED below the cap evicts nothing");

        // Over 50: inactive victims are reported in EMPTY -> RECOVERED -> LOST order.
        DeathRecordStateMachine m2 = new DeathRecordStateMachine();
        fillActive(m2, 47, 1000L);
        DeathSnapshot lost = dropped(m2, 101, 1, 1, Set.of(uuid(11)), 10L);
        m2.onEntityPickup(lost.deathId(), uuid(11), OTHER_PLAYER, PLAYER, 1, 0);
        DeathSnapshot rec = dropped(m2, 102, 1, 1, Set.of(uuid(12)), 20L);
        m2.onEntityPickup(rec.deathId(), uuid(12), PLAYER, PLAYER, 1, 0);
        CreateResult emptyFirst = m2.createEmptyDeath(uuid(1202), PLAYER, "world", 0, 64, 0, "fall", 30L);
        assertEquals(Optional.empty(), emptyFirst.evictedDeathId(), "no eviction below the cap");
        assertEquals(50, m2.sizeOf(PLAYER));

        CreateResult added = m2.createDropped(uuid(1103), PLAYER, "world", 0, 64, 0, "fall", 5000L, 1, 1,
                Set.of(uuid(99)));
        assertEquals(PruneDecision.ADDED_AFTER_PRUNING_INACTIVE, added.decision());
        assertEquals(Optional.of(uuid(1202)), added.evictedDeathId(), "EMPTY_DEATH victim reported");
        CreateResult added2 = m2.createDropped(uuid(1104), PLAYER, "world", 0, 64, 0, "fall", 5001L, 1, 1,
                Set.of(uuid(98)));
        assertEquals(Optional.of(rec.deathId()), added2.evictedDeathId(), "RECOVERED victim reported");
        CreateResult added3 = m2.createDropped(uuid(1105), PLAYER, "world", 0, 64, 0, "fall", 5002L, 1, 1,
                Set.of(uuid(97)));
        assertEquals(Optional.of(lost.deathId()), added3.evictedDeathId(), "LOST victim reported");

        // An EMPTY_DEATH creation over the cap also reports its inactive victim.
        DeathRecordStateMachine m3 = new DeathRecordStateMachine();
        fillActive(m3, 49, 1000L);
        DeathSnapshot lostOnly = dropped(m3, 201, 1, 1, Set.of(uuid(11)), 10L);
        m3.onEntityPickup(lostOnly.deathId(), uuid(11), OTHER_PLAYER, PLAYER, 1, 0);
        assertEquals(50, m3.sizeOf(PLAYER));
        CreateResult emptyEvicting = m3.createEmptyDeath(uuid(1203), PLAYER, "world", 0, 64, 0, "fall", 40L);
        assertEquals(PruneDecision.ADDED_AFTER_PRUNING_INACTIVE, emptyEvicting.decision());
        assertEquals(Optional.of(lostOnly.deathId()), emptyEvicting.evictedDeathId());

        // 50 active: EMPTY_DEATH evicts nothing, active/escrow creations evict the oldest active.
        DeathRecordStateMachine m4 = new DeathRecordStateMachine();
        fillActive(m4, 50, 1000L);
        CreateResult skipped = m4.createEmptyDeath(uuid(6001), PLAYER, "world", 0, 64, 0, "fall", 9999L, 4242L);
        assertEquals(PruneDecision.SKIPPED_ACTIVE_PROTECTED, skipped.decision());
        assertEquals(Optional.empty(), skipped.evictedDeathId(), "skipped EMPTY_DEATH evicts nothing");
        assertTrue(skipped.snapshot().isEmpty());
        CreateResult active = m4.createDropped(uuid(6002), PLAYER, "world", 0, 64, 0, "fall", 10000L, 1, 1,
                Set.of(uuid(97)));
        assertEquals(PruneDecision.ADDED_AFTER_EVICTING_OLDEST_ACTIVE, active.decision());
        assertEquals(Optional.of(uuid(5000)), active.evictedDeathId(), "oldest active victim reported");
        CreateResult escrow = m4.createEscrow(uuid(6003), PLAYER, "world", 0, 64, 0, "fall", 10001L, 7L,
                uuid(3003), 1, 1);
        assertEquals(PruneDecision.ADDED_AFTER_EVICTING_OLDEST_ACTIVE, escrow.decision());
        assertEquals(Optional.of(uuid(5001)), escrow.evictedDeathId(), "escrow also reports its victim");
    }

    @Test
    void restoreRecordPreservesAllStatesAndProtectsFiftyActive() {
        // B-242b U-P1-12: every persisted field of every state round-trips verbatim.
        DeathRecordStateMachine m = new DeathRecordStateMachine();
        List<DeathSnapshot> persisted = List.of(
                new DeathSnapshot(uuid(8001), PLAYER, "world", 1, 64, 2, "fall", State.DROPPED_ON_GROUND,
                        Optional.empty(), 100L, 3, 2, 20, 1, 0, Set.of(uuid(11), uuid(12))),
                new DeathSnapshot(uuid(8002), PLAYER, "world", 3, 64, 4, "lava", State.ESCROW_HELD,
                        Optional.of(uuid(9002)), 200L, 2, 2, 30, 0, 0, Set.of()),
                new DeathSnapshot(uuid(8003), PLAYER, "world", 5, 64, 6, "void", State.EMPTY_DEATH,
                        Optional.empty(), 300L, 0, 0, 0, 0, 0, Set.of()),
                new DeathSnapshot(uuid(8004), PLAYER, "world", 7, 64, 8, "fall", State.RECOVERED,
                        Optional.empty(), 400L, 2, 0, 0, 2, 0, Set.of()),
                new DeathSnapshot(uuid(8005), PLAYER, "world", 9, 64, 10, "lava", State.LOST,
                        Optional.empty(), 500L, 2, 0, 0, 1, 1, Set.of()));
        for (DeathSnapshot snapshot : persisted) {
            assertEquals(snapshot, m.restoreRecord(snapshot), snapshot.state().name());
        }
        assertEquals(5, m.sizeOf(PLAYER));
        // Idempotent: restoring again (even with different counts) returns the existing record.
        DeathSnapshot altered = new DeathSnapshot(uuid(8001), PLAYER, "world", 99, 99, 99, "other",
                State.LOST, Optional.empty(), 999L, 9, 9, 9, 0, 9, Set.of());
        assertEquals(persisted.get(0), m.restoreRecord(altered));
        assertEquals(State.DROPPED_ON_GROUND, m.get(uuid(8001)).orElseThrow().state());

        // 50 restored active DROPPED_ON_GROUND records: a new EMPTY_DEATH is skipped.
        DeathRecordStateMachine full = new DeathRecordStateMachine();
        for (int i = 0; i < 50; i++) {
            DeathSnapshot snapshot = new DeathSnapshot(uuid(8100 + i), PLAYER, "world", 0, 64, 0, "fall",
                    State.DROPPED_ON_GROUND, Optional.empty(), 1000L + i, 2, 1, 16, 1, 0,
                    Set.of(uuid(9100 + i)));
            assertEquals(snapshot, full.restoreRecord(snapshot));
        }
        assertEquals(50, full.sizeOf(PLAYER));
        CreateResult empty = full.createEmptyDeath(uuid(6001), PLAYER, "world", 0, 64, 0, "fall", 9999L, 4242L);
        assertEquals(PruneDecision.SKIPPED_ACTIVE_PROTECTED, empty.decision());
        assertEquals(Optional.empty(), empty.evictedDeathId());
        assertTrue(empty.snapshot().isEmpty());
        assertEquals(50, full.sizeOf(PLAYER));
        for (int i = 0; i < 50; i++) {
            assertTrue(full.get(uuid(8100 + i)).isPresent(), "restored active record " + i + " protected");
        }
    }

    @Test
    void registerTrackedEntitiesThenPickupAndRemovalAreIdempotent() {
        // B-242b U-P1-18: late-registered entities behave exactly like at-creation ones.
        DeathRecordStateMachine m = new DeathRecordStateMachine();
        UUID e1 = uuid(11);
        UUID e2 = uuid(12);
        UUID e3 = uuid(13);
        DeathSnapshot s = dropped(m, 1, 3, 48, Set.of(e1), 100L);
        UUID id = s.deathId();
        assertTrue(m.isTrackedEntity(id, e1));
        assertFalse(m.isTrackedEntity(id, e2));

        Set<UUID> late = new HashSet<>();
        late.add(e2);
        late.add(e3);
        late.add(null);
        DeathSnapshot registered = m.registerTrackedEntities(id, late).orElseThrow();
        assertEquals(Set.of(e1, e2, e3), registered.trackedEntityIds(), "null ids are filtered out");
        assertTrue(m.isTrackedEntity(id, e2));
        assertTrue(m.isTrackedEntity(id, e3));
        assertFalse(m.isTrackedEntity(id, uuid(99)));
        assertFalse(m.isTrackedEntity(uuid(9999), e2));
        assertTrue(m.registerTrackedEntities(uuid(9999), Set.of(e2)).isEmpty());
        // Re-registering the same ids is a no-op (Set semantics).
        assertEquals(registered, m.registerTrackedEntities(id, Set.of(e2, e3)).orElseThrow());

        // Full pickup of a late-registered entity counts exactly once.
        DeathSnapshot picked = m.onEntityPickup(id, e2, PLAYER, PLAYER, 16, 0).orElseThrow();
        assertEquals(2, picked.remainingStacks());
        assertEquals(1, picked.recoveredStacks());
        assertFalse(m.isTrackedEntity(id, e2));
        assertEquals(picked, m.onEntityPickup(id, e2, PLAYER, PLAYER, 16, 0).orElseThrow(),
                "duplicate pickup of a registered entity is idempotent");

        // Removal of another late-registered entity counts exactly once.
        DeathSnapshot removed = m.onEntityRemoved(id, e3, RemoveCause.DESPAWN).orElseThrow();
        assertEquals(1, removed.remainingStacks());
        assertEquals(1, removed.lostStacks());
        assertFalse(m.isTrackedEntity(id, e3));
        assertEquals(removed, m.onEntityRemoved(id, e3, RemoveCause.VOID).orElseThrow(),
                "duplicate removal of a registered entity is idempotent");
        assertEquals(State.DROPPED_ON_GROUND, m.get(id).orElseThrow().state());
    }

    private DeathSnapshot persistedSnapshot(UUID deathId, double x, long diedAtMs, int totalStacks,
            int remainingStacks, int remainingItems, int recoveredStacks, int lostStacks) {
        return new DeathSnapshot(deathId, PLAYER, "world", x, 64, 0, "fall", State.DROPPED_ON_GROUND,
                Optional.empty(), diedAtMs, totalStacks, remainingStacks, remainingItems, recoveredStacks,
                lostStacks, Set.of(uuid(11)));
    }

    @Test
    void onEscrowResolvedFalseTransitionsToLostAndIsTerminal() {
        // R2-U-P1-1: unresolved escrow (missing world / cancelled drop) -> LOST, counted once.
        DeathRecordStateMachine m = new DeathRecordStateMachine();
        m.createEscrow(uuid(2001), PLAYER, "world", 1, 64, 2, "lava", 100L, 5L, uuid(3001), 3, 30);
        assertThrows(NullPointerException.class, () -> m.onEscrowResolved(null, false));
        assertTrue(m.onEscrowResolved(uuid(9999), false).isEmpty());
        DeathSnapshot droppedSnap = dropped(m, 1, 2, 32, Set.of(uuid(11)), 100L);
        assertTrue(m.onEscrowResolved(droppedSnap.deathId(), false).isEmpty(),
                "only ESCROW_HELD records can be escrow-resolved");
        assertEquals(droppedSnap, m.get(droppedSnap.deathId()).orElseThrow());

        DeathSnapshot lost = m.onEscrowResolved(uuid(2001), false).orElseThrow();
        assertEquals(State.LOST, lost.state());
        assertEquals(0, lost.remainingStacks());
        assertEquals(0, lost.remainingItems());
        assertEquals(0, lost.recoveredStacks());
        assertEquals(lost.totalStacks(), lost.lostStacks(), "every stack is accounted as lost");
        assertEquals(3, lost.lostStacks());
        assertTrue(lost.trackedEntityIds().isEmpty());
        assertTrue(m.onEscrowResolved(uuid(2001), false).isEmpty(), "second resolve must be empty");
        assertTrue(m.onEscrowResolved(uuid(2001), true).isEmpty());
        assertEquals(lost, m.get(uuid(2001)).orElseThrow(), "no double counting after terminal LOST");
    }

    @Test
    void onEscrowResolvedTrueMatchesFullyRecovered() {
        DeathRecordStateMachine m = new DeathRecordStateMachine();
        m.createEscrow(uuid(2002), PLAYER, "world", 1, 64, 2, "lava", 100L, 6L, uuid(3002), 2, 20);
        DeathSnapshot recovered = m.onEscrowResolved(uuid(2002), true).orElseThrow();
        assertEquals(State.RECOVERED, recovered.state());
        assertEquals(recovered.totalStacks(), recovered.recoveredStacks());
        assertEquals(2, recovered.recoveredStacks());
        assertEquals(0, recovered.remainingStacks());
        assertEquals(0, recovered.remainingItems());
        assertEquals(0, recovered.lostStacks());
        assertTrue(recovered.trackedEntityIds().isEmpty());
        assertTrue(m.onEscrowResolved(uuid(2002), true).isEmpty());

        // The pre-existing onEscrowFullyRecovered entry point reaches the same state.
        DeathRecordStateMachine legacy = new DeathRecordStateMachine();
        legacy.createEscrow(uuid(2002), PLAYER, "world", 1, 64, 2, "lava", 100L, 6L, uuid(3002), 2, 20);
        assertEquals(recovered, legacy.onEscrowFullyRecovered(uuid(2002)).orElseThrow());
    }

    @Test
    void onEscrowResolvedLostLeavesFiftyActiveFrame() {
        DeathRecordStateMachine m = new DeathRecordStateMachine();
        fillActive(m, 49, 1000L);
        m.createEscrow(uuid(2001), PLAYER, "world", 0, 64, 0, "lava", 2000L, 5L, uuid(3001), 2, 20);
        assertEquals(50, m.sizeOf(PLAYER));
        assertEquals(PruneDecision.SKIPPED_ACTIVE_PROTECTED,
                m.createEmptyDeath(uuid(6001), PLAYER, "world", 0, 64, 0, "fall", 9999L, 4242L).decision());

        assertEquals(State.LOST, m.onEscrowResolved(uuid(2001), false).orElseThrow().state());
        CreateResult empty = m.createEmptyDeath(uuid(6001), PLAYER, "world", 0, 64, 0, "fall", 9999L, 4242L);
        assertEquals(PruneDecision.ADDED_AFTER_PRUNING_INACTIVE, empty.decision(),
                "LOST record no longer occupies the active 50-record protection frame");
        assertEquals(Optional.of(uuid(2001)), empty.evictedDeathId());
        assertTrue(empty.snapshot().isPresent());
        assertEquals(50, m.sizeOf(PLAYER));
    }

    @Test
    void markManuallyRecoveredFromDroppedAndEscrow() {
        // R2-U-P1-1: manual recovery finalizes either active state as RECOVERED.
        DeathRecordStateMachine m = new DeathRecordStateMachine();
        assertThrows(NullPointerException.class, () -> m.markManuallyRecovered(null));
        assertTrue(m.markManuallyRecovered(uuid(9999)).isEmpty());

        UUID e1 = uuid(11);
        UUID e2 = uuid(12);
        UUID e3 = uuid(13);
        DeathSnapshot s = dropped(m, 1, 3, 48, Set.of(e1, e2, e3), 100L);
        m.onEntityPickup(s.deathId(), e1, PLAYER, PLAYER, 16, 0); // recovered 1, remaining 2
        DeathSnapshot manual = m.markManuallyRecovered(s.deathId()).orElseThrow();
        assertEquals(State.RECOVERED, manual.state());
        assertEquals(3, manual.recoveredStacks(), "already-recovered plus remaining stacks, capped at total");
        assertEquals(0, manual.remainingStacks());
        assertEquals(0, manual.remainingItems());
        assertEquals(0, manual.lostStacks());
        assertTrue(manual.trackedEntityIds().isEmpty());
        assertTrue(m.markManuallyRecovered(s.deathId()).isEmpty(), "second manual recovery must be empty");

        // Terminal: later tracking events must not change the record at all.
        assertEquals(manual, m.registerTrackedEntities(s.deathId(), Set.of(uuid(99))).orElseThrow());
        assertFalse(m.isTrackedEntity(s.deathId(), uuid(99)));
        assertEquals(manual, m.onEntityRemoved(s.deathId(), e2, RemoveCause.DESPAWN).orElseThrow());
        assertEquals(manual, m.onEntityPickup(s.deathId(), e2, PLAYER, PLAYER, 16, 0).orElseThrow());
        assertEquals(manual, m.get(s.deathId()).orElseThrow());

        // ESCROW_HELD: remainingStacks equals totalStacks, so all stacks become recovered.
        DeathRecordStateMachine m2 = new DeathRecordStateMachine();
        m2.createEscrow(uuid(2001), PLAYER, "world", 1, 64, 2, "lava", 100L, 5L, uuid(3001), 3, 30);
        DeathSnapshot escrow = m2.get(uuid(2001)).orElseThrow();
        assertEquals(escrow.totalStacks(), escrow.remainingStacks());
        DeathSnapshot manualEscrow = m2.markManuallyRecovered(uuid(2001)).orElseThrow();
        assertEquals(State.RECOVERED, manualEscrow.state());
        assertEquals(3, manualEscrow.recoveredStacks());
        assertEquals(0, manualEscrow.remainingStacks());
        assertEquals(0, manualEscrow.remainingItems());
        assertTrue(manualEscrow.trackedEntityIds().isEmpty());
        assertTrue(m2.markManuallyRecovered(uuid(2001)).isEmpty());
        assertEquals(manualEscrow, m2.registerTrackedEntities(uuid(2001), Set.of(uuid(99))).orElseThrow());
        assertEquals(manualEscrow, m2.onEntityRemoved(uuid(2001), uuid(99), RemoveCause.DESPAWN).orElseThrow());
        assertEquals(manualEscrow, m2.get(uuid(2001)).orElseThrow());

        // Inactive records are not manually recoverable.
        m2.createEmptyDeath(uuid(2002), PLAYER, "world", 0, 64, 0, "fall", 110L);
        assertTrue(m2.markManuallyRecovered(uuid(2002)).isEmpty());
    }

    @Test
    void markManuallyRecoveredFreesFiftyActiveFrame() {
        DeathRecordStateMachine m = new DeathRecordStateMachine();
        fillActive(m, 50, 1000L);
        assertEquals(PruneDecision.SKIPPED_ACTIVE_PROTECTED,
                m.createEmptyDeath(uuid(6001), PLAYER, "world", 0, 64, 0, "fall", 9999L, 4242L).decision());

        assertEquals(State.RECOVERED, m.markManuallyRecovered(uuid(5000)).orElseThrow().state());
        CreateResult empty = m.createEmptyDeath(uuid(6001), PLAYER, "world", 0, 64, 0, "fall", 9999L, 4242L);
        assertEquals(PruneDecision.ADDED_AFTER_PRUNING_INACTIVE, empty.decision(),
                "one manually recovered slot lets a new EMPTY_DEATH in");
        assertEquals(Optional.of(uuid(5000)), empty.evictedDeathId());
        assertTrue(empty.snapshot().isPresent());
        assertEquals(50, m.sizeOf(PLAYER));
    }

    @Test
    void restoreRecordRejectsInvalidSnapshots() {
        // R2-U-P2-3: corrupt persisted snapshots are refused instead of restored verbatim.
        DeathRecordStateMachine m = new DeathRecordStateMachine();
        assertThrows(NullPointerException.class, () -> m.restoreRecord(null));
        assertThrows(IllegalArgumentException.class,
                () -> m.restoreRecord(persistedSnapshot(uuid(8101), Double.NaN, 100L, 2, 1, 16, 1, 0)));
        assertThrows(IllegalArgumentException.class,
                () -> m.restoreRecord(persistedSnapshot(uuid(8102), Double.POSITIVE_INFINITY, 100L, 2, 1, 16, 1, 0)));
        assertThrows(IllegalArgumentException.class,
                () -> m.restoreRecord(persistedSnapshot(uuid(8103), 1, -1L, 2, 1, 16, 1, 0)));
        assertThrows(IllegalArgumentException.class,
                () -> m.restoreRecord(persistedSnapshot(uuid(8104), 1, 100L, -1, 1, 16, 1, 0)));
        assertThrows(IllegalArgumentException.class,
                () -> m.restoreRecord(persistedSnapshot(uuid(8105), 1, 100L, 2, -1, 16, 1, 0)));
        assertThrows(IllegalArgumentException.class,
                () -> m.restoreRecord(persistedSnapshot(uuid(8106), 1, 100L, 2, 1, -1, 1, 0)));
        assertThrows(IllegalArgumentException.class,
                () -> m.restoreRecord(persistedSnapshot(uuid(8107), 1, 100L, 2, 1, 16, -1, 0)));
        assertThrows(IllegalArgumentException.class,
                () -> m.restoreRecord(persistedSnapshot(uuid(8108), 1, 100L, 2, 1, 16, 1, -1)));
        for (int n = 8101; n <= 8108; n++) {
            assertTrue(m.get(uuid(n)).isEmpty(), "rejected snapshot " + n + " must not be registered");
        }
        // Control: the same shape with valid values is still restored verbatim.
        DeathSnapshot valid = persistedSnapshot(uuid(8199), 1, 100L, 2, 1, 16, 1, 0);
        assertEquals(valid, m.restoreRecord(valid));
    }

    @Test
    void creationValidation() {
        DeathRecordStateMachine m = new DeathRecordStateMachine();
        assertThrows(IllegalArgumentException.class, () -> m.createDropped(uuid(1), PLAYER, "world",
                0, 64, 0, "x", 0L, 0, 0, Set.of()));
        assertThrows(IllegalArgumentException.class, () -> m.createDropped(uuid(1), PLAYER, "world",
                Double.NaN, 64, 0, "x", 0L, 1, 1, Set.of(uuid(11))));
        assertThrows(IllegalArgumentException.class, () -> m.createDropped(uuid(1), PLAYER, "world",
                0, 64, 0, "x", 0L, 1, 1, Set.of(uuid(11), uuid(12))));
        assertThrows(IllegalArgumentException.class, () -> m.createEscrow(uuid(1), PLAYER, "world",
                0, 64, 0, "x", 0L, 0L, uuid(2), 0, 0));
    }
}
