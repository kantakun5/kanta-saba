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
