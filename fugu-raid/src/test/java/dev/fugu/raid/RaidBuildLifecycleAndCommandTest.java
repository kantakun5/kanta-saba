package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

/** Tests for the waiting-queue/return-location lifecycle, seed parsing, and immutability. */
final class RaidBuildLifecycleAndCommandTest {
    private static final UUID ALICE = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private static final UUID BOB = UUID.fromString("00000000-0000-0000-0000-00000000000b");
    private static final UUID CAROL = UUID.fromString("00000000-0000-0000-0000-00000000000c");
    private static final UUID DAVE = UUID.fromString("00000000-0000-0000-0000-00000000000d");
    private static final UUID ERIN = UUID.fromString("00000000-0000-0000-0000-00000000000e");

    private static RaidBuildLifecycle.PendingTeleport pending(
            UUID uuid, Long seed, boolean evacuated) {
        return new RaidBuildLifecycle.PendingTeleport(uuid, seed, evacuated);
    }

    // ---------------------------------------------------------------- queue basics

    @Test
    void enqueueStoresAndOverwritesPendingTeleport() {
        RaidBuildLifecycle<String> lifecycle = new RaidBuildLifecycle<>();

        lifecycle.enqueue(ALICE, null, false);
        assertEquals(1, lifecycle.waitingCount());
        assertTrue(lifecycle.isWaiting(ALICE));
        assertEquals(List.of(pending(ALICE, null, false)), lifecycle.snapshot());

        lifecycle.enqueue(ALICE, 99L, false);
        assertEquals(List.of(pending(ALICE, 99L, false)), lifecycle.snapshot());
        assertEquals(1, lifecycle.waitingCount(), "same UUID must not duplicate entries");

        lifecycle.enqueue(ALICE, null, false);
        assertEquals(
                List.of(pending(ALICE, 99L, false)),
                lifecycle.snapshot(),
                "absent seed must keep the previously requested seed");

        lifecycle.enqueue(ALICE, 42L, false);
        assertEquals(List.of(pending(ALICE, 42L, false)), lifecycle.snapshot());
    }

    @Test
    void evacuationPromotesPendingAndDropsRequestedSeed() {
        RaidBuildLifecycle<String> lifecycle = new RaidBuildLifecycle<>();
        lifecycle.enqueue(ALICE, 42L, false);

        lifecycle.enqueue(ALICE, 42L, true);

        RaidBuildLifecycle.PendingTeleport entry = lifecycle.snapshot().get(0);
        assertTrue(entry.evacuatedFromRaid(), "evacuated flag must be sticky");
        assertNull(entry.requestedSeed(), "evacuated players follow the active generation");
        assertEquals(pending(ALICE, null, true), entry);

        lifecycle.enqueue(ALICE, 7L, false);
        assertEquals(
                pending(ALICE, null, true),
                lifecycle.snapshot().get(0),
                "already evacuated entries stay evacuated");
    }

    @Test
    void cancelWaitRemovesSingleEntry() {
        RaidBuildLifecycle<String> lifecycle = new RaidBuildLifecycle<>();
        lifecycle.enqueue(ALICE, 5L, false);
        lifecycle.enqueue(BOB, 6L, false);

        assertEquals(pending(ALICE, 5L, false), lifecycle.cancelWait(ALICE));
        assertFalse(lifecycle.isWaiting(ALICE));
        assertTrue(lifecycle.isWaiting(BOB));
        assertEquals(1, lifecycle.waitingCount());

        assertNull(lifecycle.cancelWait(ALICE), "second cancel is a no-op");
        assertNull(lifecycle.cancelWait(null));
        assertNull(lifecycle.cancelWait(UUID.randomUUID()));
    }

    @Test
    void drainAllEmptiesQueue() {
        RaidBuildLifecycle<String> lifecycle = new RaidBuildLifecycle<>();
        lifecycle.enqueue(ALICE, null, false);
        lifecycle.enqueue(BOB, 100L, false);

        List<RaidBuildLifecycle.PendingTeleport> drained = lifecycle.drainAll();

        assertEquals(
                List.of(pending(ALICE, null, false), pending(BOB, 100L, false)), drained);
        assertEquals(0, lifecycle.waitingCount());
        assertFalse(lifecycle.isWaiting(ALICE));
        assertTrue(lifecycle.drainAll().isEmpty(), "second drain must be empty");
    }

    @Test
    void snapshotIsIndependentOfLaterMutations() {
        RaidBuildLifecycle<String> lifecycle = new RaidBuildLifecycle<>();
        lifecycle.enqueue(ALICE, null, false);
        List<RaidBuildLifecycle.PendingTeleport> snapshot = lifecycle.snapshot();

        lifecycle.enqueue(BOB, 1L, false);
        assertEquals(1, snapshot.size(), "snapshot must not see later enqueues");
    }

    // ---------------------------------------------------------------- supersede

    @Test
    void onSupersedeKeepsNullMatchingAndEvacuatedWaits() {
        RaidBuildLifecycle<String> lifecycle = new RaidBuildLifecycle<>();
        lifecycle.enqueue(ALICE, null, false); // follows whatever generation is active
        lifecycle.enqueue(BOB, 100L, false); // matches the new seed
        lifecycle.enqueue(CAROL, 200L, false); // stale seed -> dropped
        lifecycle.enqueue(DAVE, 200L, true); // evacuated -> kept even with a stale seed

        List<RaidBuildLifecycle.PendingTeleport> dropped = lifecycle.onSupersede(100L);

        assertEquals(List.of(pending(CAROL, 200L, false)), dropped);
        assertEquals(3, lifecycle.waitingCount());
        assertTrue(lifecycle.isWaiting(ALICE));
        assertTrue(lifecycle.isWaiting(BOB));
        assertFalse(lifecycle.isWaiting(CAROL));
        assertTrue(lifecycle.isWaiting(DAVE));
    }

    @Test
    void doubleSupersedeKeepsOnlyCompatibleWaits() {
        RaidBuildLifecycle<String> lifecycle = new RaidBuildLifecycle<>();
        lifecycle.enqueue(ALICE, null, false); // null seed: follows every generation
        lifecycle.enqueue(BOB, 100L, false); // generation A
        lifecycle.evacuateInRaidPlayers(List.of(DAVE), uuid -> true); // evacuated: follows every generation

        assertEquals(
                List.of(pending(BOB, 100L, false)),
                lifecycle.onSupersede(200L),
                "A -> B drops only the A-seed waiter");

        lifecycle.enqueue(CAROL, 200L, false); // joins generation B

        assertEquals(
                List.of(pending(CAROL, 200L, false)),
                lifecycle.onSupersede(300L),
                "B -> C drops only the B-seed waiter");

        assertTrue(lifecycle.onSupersede(300L).isEmpty(), "C keeps ALICE and DAVE");
        assertEquals(2, lifecycle.waitingCount());
        assertTrue(lifecycle.isWaiting(ALICE));
        assertFalse(lifecycle.isWaiting(BOB));
        assertFalse(lifecycle.isWaiting(CAROL));
        assertTrue(lifecycle.isWaiting(DAVE));
        assertEquals(pending(DAVE, null, true), lifecycle.snapshot().get(1));
    }

    // ---------------------------------------------------------------- R2-P1-01 evacuation

    @Test
    void evacuationSucceedsForEveryone() {
        RaidBuildLifecycle<String> lifecycle = new RaidBuildLifecycle<>();
        lifecycle.saveReturnIfAbsent(ALICE, "alice-home");
        lifecycle.saveReturnIfAbsent(BOB, "bob-home");

        RaidBuildLifecycle.EvacuationResult result =
                lifecycle.evacuateInRaidPlayers(List.of(ALICE, BOB), uuid -> true);

        assertTrue(result.allSucceeded());
        assertNull(result.failedUuid());
        assertEquals(List.of(ALICE, BOB), result.evacuatedUuids());
        assertEquals(2, lifecycle.waitingCount());
        assertEquals(pending(ALICE, null, true), lifecycle.snapshot().get(0));
        assertEquals(pending(BOB, null, true), lifecycle.snapshot().get(1));
        assertEquals("alice-home", lifecycle.getReturn(ALICE));
        assertEquals("bob-home", lifecycle.getReturn(BOB));
        assertThrows(
                UnsupportedOperationException.class,
                () -> result.evacuatedUuids().add(CAROL),
                "evacuatedUuids must be immutable");
    }

    @Test
    void evacuationStopsAtFirstFailureAndPreservesReturns() {
        RaidBuildLifecycle<String> lifecycle = new RaidBuildLifecycle<>();
        lifecycle.saveReturnIfAbsent(ALICE, "alice-home");
        lifecycle.saveReturnIfAbsent(BOB, "bob-home");
        lifecycle.saveReturnIfAbsent(CAROL, "carol-home");

        RaidBuildLifecycle.EvacuationResult result =
                lifecycle.evacuateInRaidPlayers(
                        List.of(ALICE, BOB, CAROL), uuid -> !uuid.equals(BOB));

        assertFalse(result.allSucceeded());
        assertEquals(BOB, result.failedUuid());
        assertEquals(List.of(ALICE), result.evacuatedUuids(), "players after the failure are skipped");
        assertTrue(lifecycle.isWaiting(ALICE));
        assertFalse(lifecycle.isWaiting(BOB), "failed player must not be queued");
        assertFalse(lifecycle.isWaiting(CAROL));
        assertEquals("alice-home", lifecycle.getReturn(ALICE));
        assertEquals("bob-home", lifecycle.getReturn(BOB));
        assertEquals("carol-home", lifecycle.getReturn(CAROL));
    }

    @Test
    void onBuildFailedReleasesOnlyEvacuatedReturnsAndReopensQueue() {
        RaidBuildLifecycle<String> lifecycle = new RaidBuildLifecycle<>();
        lifecycle.saveReturnIfAbsent(ALICE, "alice-home");
        lifecycle.saveReturnIfAbsent(BOB, "bob-home");

        lifecycle.evacuateInRaidPlayers(List.of(ALICE, BOB), uuid -> !uuid.equals(BOB));

        List<RaidBuildLifecycle.PendingTeleport> drained = lifecycle.onBuildFailed();

        assertEquals(List.of(pending(ALICE, null, true)), drained);
        assertEquals(0, lifecycle.waitingCount(), "failure drains the waiting queue");
        assertNull(lifecycle.getReturn(ALICE), "evacuated return location is released on failure");
        assertEquals(
                "bob-home",
                lifecycle.getReturn(BOB),
                "never-evacuated return location must survive the failure");

        lifecycle.enqueue(CAROL, null, false);
        assertEquals(1, lifecycle.waitingCount(), "a later enqueue must be accepted");
        assertTrue(lifecycle.isWaiting(CAROL));
    }

    @Test
    void evacuationSkipsNullEntriesAndHandlesEmptyInput() {
        RaidBuildLifecycle<String> lifecycle = new RaidBuildLifecycle<>();
        lifecycle.saveReturnIfAbsent(ALICE, "alice-home");

        RaidBuildLifecycle.EvacuationResult result =
                lifecycle.evacuateInRaidPlayers(Arrays.asList(null, ALICE, null), uuid -> true);

        assertTrue(result.allSucceeded());
        assertEquals(List.of(ALICE), result.evacuatedUuids());

        RaidBuildLifecycle.EvacuationResult empty =
                lifecycle.evacuateInRaidPlayers(List.of(), uuid -> false);
        assertTrue(empty.allSucceeded());
        assertTrue(empty.evacuatedUuids().isEmpty());
        assertNull(empty.failedUuid());
    }

    // ---------------------------------------------------------------- R2-P1-02 late join/respawn

    @Test
    void lateJoinDuringPlacingEvacuatesWhenTeleportSucceeds() {
        RaidBuildLifecycle<String> lifecycle = new RaidBuildLifecycle<>();
        lifecycle.saveReturnIfAbsent(DAVE, "dave-home");

        assertTrue(lifecycle.onLateJoinDuringPlacing(DAVE, uuid -> true));

        assertEquals(pending(DAVE, null, true), lifecycle.snapshot().get(0));
        assertEquals("dave-home", lifecycle.getReturn(DAVE));
    }

    @Test
    void lateJoinDuringPlacingLeavesStateUntouchedOnTeleportFailure() {
        RaidBuildLifecycle<String> lifecycle = new RaidBuildLifecycle<>();
        lifecycle.saveReturnIfAbsent(DAVE, "dave-home");

        assertFalse(lifecycle.onLateJoinDuringPlacing(DAVE, uuid -> false));

        assertEquals(0, lifecycle.waitingCount());
        assertFalse(lifecycle.isWaiting(DAVE));
        assertEquals("dave-home", lifecycle.getReturn(DAVE));
    }

    @Test
    void respawnDuringPlacingQueuesReturnAndReusesSavedLocation() {
        RaidBuildLifecycle<String> lifecycle = new RaidBuildLifecycle<>();
        lifecycle.saveReturnIfAbsent(DAVE, "dave-home");

        assertEquals("dave-home", lifecycle.onRespawnDuringPlacing(DAVE));

        assertEquals(pending(DAVE, null, true), lifecycle.snapshot().get(0));
        assertEquals("dave-home", lifecycle.getReturn(DAVE));
    }

    @Test
    void respawnDuringPlacingReturnsNullWithoutSavedLocation() {
        RaidBuildLifecycle<String> lifecycle = new RaidBuildLifecycle<>();

        assertNull(lifecycle.onRespawnDuringPlacing(ERIN));

        assertEquals(pending(ERIN, null, true), lifecycle.snapshot().get(0));
        assertNull(lifecycle.getReturn(ERIN));
    }

    // ---------------------------------------------------------------- R2-P2-02 quit

    @Test
    void quitOfEvacuatedWaiterClearsWaitAndReturn() {
        RaidBuildLifecycle<String> lifecycle = new RaidBuildLifecycle<>();
        lifecycle.saveReturnIfAbsent(ALICE, "alice-home");
        lifecycle.enqueue(ALICE, null, true);

        assertEquals(pending(ALICE, null, true), lifecycle.onPlayerQuit(ALICE));

        assertFalse(lifecycle.isWaiting(ALICE));
        assertNull(lifecycle.getReturn(ALICE), "evacuated quit releases the return location");
        assertEquals(0, lifecycle.waitingCount());
    }

    @Test
    void quitOfRaidPlayerKeepsReturnLocation() {
        RaidBuildLifecycle<String> lifecycle = new RaidBuildLifecycle<>();
        lifecycle.saveReturnIfAbsent(BOB, "bob-home");

        assertNull(lifecycle.onPlayerQuit(BOB), "in-raid players are not in the waiting queue");

        assertEquals(
                "bob-home",
                lifecycle.getReturn(BOB),
                "a normal in-raid quit must not lose the return location");
    }

    @Test
    void quitOfPlainWaiterKeepsReturnLocation() {
        RaidBuildLifecycle<String> lifecycle = new RaidBuildLifecycle<>();
        lifecycle.saveReturnIfAbsent(CAROL, "carol-home");
        lifecycle.enqueue(CAROL, 42L, false);

        assertEquals(pending(CAROL, 42L, false), lifecycle.onPlayerQuit(CAROL));

        assertFalse(lifecycle.isWaiting(CAROL));
        assertEquals(
                "carol-home",
                lifecycle.getReturn(CAROL),
                "non-evacuated waiters keep their return location");
    }

    // ---------------------------------------------------------------- onLeave paths

    @Test
    void leaveFromRaidReturnsAndDeletesSavedLocation() {
        RaidBuildLifecycle<String> lifecycle = new RaidBuildLifecycle<>();
        lifecycle.saveReturnIfAbsent(ALICE, "alice-home");

        RaidBuildLifecycle.LeaveResult<String> result = lifecycle.onLeave(ALICE, true);

        assertTrue(result.wasInRaid());
        assertFalse(result.cancelledWait());
        assertEquals("alice-home", result.returnLocation());
        assertNull(lifecycle.getReturn(ALICE), "leave consumes the stored return location");
    }

    @Test
    void leaveFromRaidWithoutSavedLocationReturnsNull() {
        RaidBuildLifecycle<String> lifecycle = new RaidBuildLifecycle<>();

        RaidBuildLifecycle.LeaveResult<String> result = lifecycle.onLeave(BOB, true);

        assertTrue(result.wasInRaid());
        assertFalse(result.cancelledWait());
        assertNull(result.returnLocation());
        assertNull(lifecycle.getReturn(BOB));
    }

    @Test
    void leaveFromRaidAlsoCancelsPendingWait() {
        RaidBuildLifecycle<String> lifecycle = new RaidBuildLifecycle<>();
        lifecycle.saveReturnIfAbsent(ALICE, "alice-home");
        lifecycle.enqueue(ALICE, 42L, false);

        RaidBuildLifecycle.LeaveResult<String> result = lifecycle.onLeave(ALICE, true);

        assertTrue(result.wasInRaid());
        assertTrue(result.cancelledWait());
        assertEquals("alice-home", result.returnLocation());
        assertFalse(lifecycle.isWaiting(ALICE));
    }

    @Test
    void leaveOutsideRaidCancelsEvacuatedWaitAndDeletesReturn() {
        RaidBuildLifecycle<String> lifecycle = new RaidBuildLifecycle<>();
        lifecycle.saveReturnIfAbsent(DAVE, "dave-home");
        lifecycle.enqueue(DAVE, null, true);

        RaidBuildLifecycle.LeaveResult<String> result = lifecycle.onLeave(DAVE, false);

        assertFalse(result.wasInRaid());
        assertTrue(result.cancelledWait());
        assertNull(result.returnLocation());
        assertFalse(lifecycle.isWaiting(DAVE));
        assertNull(
                lifecycle.getReturn(DAVE),
                "cancelling an evacuated wait releases the holding location");
    }

    @Test
    void leaveOutsideRaidCancelsPlainWaitButKeepsReturn() {
        RaidBuildLifecycle<String> lifecycle = new RaidBuildLifecycle<>();
        lifecycle.saveReturnIfAbsent(CAROL, "carol-home");
        lifecycle.enqueue(CAROL, 42L, false);

        RaidBuildLifecycle.LeaveResult<String> result = lifecycle.onLeave(CAROL, false);

        assertFalse(result.wasInRaid());
        assertTrue(result.cancelledWait());
        assertNull(result.returnLocation());
        assertFalse(lifecycle.isWaiting(CAROL));
        assertEquals("carol-home", lifecycle.getReturn(CAROL));
    }

    @Test
    void leaveOfUnrelatedPlayerChangesNothing() {
        RaidBuildLifecycle<String> lifecycle = new RaidBuildLifecycle<>();
        lifecycle.saveReturnIfAbsent(ERIN, "erin-home");

        RaidBuildLifecycle.LeaveResult<String> result = lifecycle.onLeave(ERIN, false);

        assertFalse(result.wasInRaid());
        assertFalse(result.cancelledWait());
        assertNull(result.returnLocation());
        assertEquals("erin-home", lifecycle.getReturn(ERIN));
        assertEquals(0, lifecycle.waitingCount());
    }

    // ---------------------------------------------------------------- return-location store

    @Test
    void saveReturnIfAbsentKeepsTheFirstLocation() {
        RaidBuildLifecycle<String> lifecycle = new RaidBuildLifecycle<>();

        assertNull(lifecycle.saveReturnIfAbsent(ALICE, "first"), "first save wins");
        assertEquals("first", lifecycle.getReturn(ALICE));
        assertEquals(
                "first",
                lifecycle.saveReturnIfAbsent(ALICE, "second"),
                "existing location is returned and kept");
        assertEquals("first", lifecycle.getReturn(ALICE));
        assertEquals(
                "first",
                lifecycle.saveReturnIfAbsent(ALICE, "third"),
                "re-entry must not overwrite the original location");
        assertEquals("first", lifecycle.getReturn(ALICE));
    }

    @Test
    void removeReturnIfMatchesRollsBackOnlyTheNewLocation() {
        RaidBuildLifecycle<String> lifecycle = new RaidBuildLifecycle<>();
        lifecycle.saveReturnIfAbsent(ALICE, "home");

        assertFalse(
                lifecycle.removeReturnIfMatches(ALICE, "other"),
                "mismatched rollback keeps the stored location");
        assertEquals("home", lifecycle.getReturn(ALICE));

        assertTrue(lifecycle.removeReturnIfMatches(ALICE, "home"));
        assertNull(lifecycle.getReturn(ALICE));

        assertFalse(lifecycle.removeReturnIfMatches(null, "home"));
        assertFalse(lifecycle.removeReturnIfMatches(ALICE, null));

        lifecycle.saveReturnIfAbsent(BOB, "bob-home");
        assertThrows(NullPointerException.class, () -> lifecycle.saveReturnIfAbsent(null, "x"));
        assertThrows(NullPointerException.class, () -> lifecycle.saveReturnIfAbsent(BOB, null));
        assertEquals("bob-home", lifecycle.getReturn(BOB));
    }

    @Test
    void entranceTeleportFailureRollsBackOnlyNewlySavedLocation() {
        RaidBuildLifecycle<String> lifecycle = new RaidBuildLifecycle<>();

        // First entrance attempt: no previous location, teleport fails -> rollback removes it.
        String savedThisTime = lifecycle.saveReturnIfAbsent(ALICE, "alice-home");
        assertNull(savedThisTime);
        assertTrue(lifecycle.removeReturnIfMatches(ALICE, "alice-home"));
        assertNull(lifecycle.getReturn(ALICE));

        // Second attempt while an older location exists: rollback must not delete the older one.
        lifecycle.saveReturnIfAbsent(ALICE, "original-home");
        assertFalse(lifecycle.removeReturnIfMatches(ALICE, "alice-home"));
        assertEquals("original-home", lifecycle.getReturn(ALICE));
    }

    @Test
    void clearReturnsEmptiesOnlyReturnLocations() {
        RaidBuildLifecycle<String> lifecycle = new RaidBuildLifecycle<>();
        lifecycle.saveReturnIfAbsent(ALICE, "alice-home");
        lifecycle.enqueue(BOB, 7L, false);

        lifecycle.clearReturns();

        assertNull(lifecycle.getReturn(ALICE));
        assertTrue(lifecycle.isWaiting(BOB), "clearReturns must not touch the waiting queue");
    }

    // ---------------------------------------------------------------- seed parsing

    @Test
    void parseSeedReportsAbsentValues() {
        assertEquals(new RaidCommand.SeedParseResult.Absent(), RaidCommand.parseSeed(null));
        assertEquals(
                new RaidCommand.SeedParseResult.Absent(), RaidCommand.parseSeed(new String[0]));
        assertEquals(
                new RaidCommand.SeedParseResult.Absent(),
                RaidCommand.parseSeed(new String[] {"test"}));
        assertEquals(
                new RaidCommand.SeedParseResult.Absent(),
                RaidCommand.parseSeed(new String[] {"rebuild"}));
    }

    @Test
    void parseSeedAcceptsPositiveNegativeAndZero() {
        assertEquals(
                new RaidCommand.SeedParseResult.Valid(123L),
                RaidCommand.parseSeed(new String[] {"test", "123"}));
        assertEquals(
                new RaidCommand.SeedParseResult.Valid(-5L),
                RaidCommand.parseSeed(new String[] {"test", "-5"}));
        assertEquals(
                new RaidCommand.SeedParseResult.Valid(0L),
                RaidCommand.parseSeed(new String[] {"rebuild", "0"}));
        assertEquals(
                new RaidCommand.SeedParseResult.Valid(Long.MAX_VALUE),
                RaidCommand.parseSeed(new String[] {"test", Long.toString(Long.MAX_VALUE)}));
        assertEquals(
                new RaidCommand.SeedParseResult.Valid(Long.MIN_VALUE),
                RaidCommand.parseSeed(new String[] {"test", Long.toString(Long.MIN_VALUE)}));
        assertEquals(
                RaidCommand.SeedParseResult.Status.VALID,
                RaidCommand.parseSeed(new String[] {"test", "7"}).status());
    }

    @Test
    void parseSeedRejectsGarbageAndOverflow() {
        for (String raw :
                new String[] {
                    "abc", "", " ", "1.5", "+", "0x10", "9223372036854775808",
                    "-9223372036854775809"
                }) {
            assertEquals(
                    RaidCommand.SeedParseResult.Status.INVALID,
                    RaidCommand.parseSeed(new String[] {"test", raw}).status(),
                    "expected INVALID for seed '" + raw + "'");
        }
        assertEquals(
                new RaidCommand.SeedParseResult.Invalid(),
                RaidCommand.parseSeed(new String[] {"rebuild", "nope"}));
        assertEquals(
                RaidCommand.SeedParseResult.Status.ABSENT,
                RaidCommand.parseSeed(new String[] {"test"}).status());
    }

    // ---------------------------------------------------------------- immutability (P2-01)

    @Test
    void layoutDeepCopiesConnectionsAndCells() {
        RaidCell cell = new RaidCell(1, 2);
        Set<RaidDirection> liveSet = new HashSet<>();
        liveSet.add(RaidDirection.EAST);
        Map<RaidCell, Set<RaidDirection>> liveConnections = new HashMap<>();
        liveConnections.put(cell, liveSet);
        Map<RaidCell, RaidModuleType> liveTypes = new HashMap<>();
        liveTypes.put(cell, RaidModuleType.JUNCTION);
        List<RaidCell> liveCells = new ArrayList<>();
        liveCells.add(cell);

        RaidLayout layout =
                new RaidLayout(2, 3, 55L, cell, cell, liveCells, liveConnections, liveTypes);

        liveSet.add(RaidDirection.NORTH);
        liveConnections.clear();
        liveTypes.clear();
        liveCells.clear();

        assertEquals(Set.of(RaidDirection.EAST), layout.connections(cell));
        assertEquals(RaidModuleType.JUNCTION, layout.type(cell));
        assertEquals(List.of(cell), layout.cells());
        assertEquals(1, layout.degree(cell));
        assertTrue(layout.connected(cell, RaidDirection.EAST));
        assertFalse(layout.connected(cell, RaidDirection.NORTH));

        assertThrows(
                UnsupportedOperationException.class,
                () -> layout.connections(cell).add(RaidDirection.SOUTH));
        assertThrows(UnsupportedOperationException.class, () -> layout.cells().add(cell));
        assertThrows(
                UnsupportedOperationException.class,
                () -> layout.types().put(cell, RaidModuleType.LOOT));
        assertThrows(
                UnsupportedOperationException.class,
                () -> layout.connections().put(cell, Set.of(RaidDirection.WEST)));
    }

    @Test
    void layoutDefaultsForUnknownCells() {
        RaidLayout layout = RaidLayoutGenerator.generate(3, 4, 12345L);
        RaidCell unknown = new RaidCell(99, 99);
        assertEquals(Set.of(), layout.connections(unknown));
        assertEquals(RaidModuleType.CORRIDOR, layout.type(unknown));
        assertEquals(0, layout.degree(unknown));
    }

    @Test
    void buildPlanDeepCopiesEditsAndChests() {
        RaidLayout layout = RaidLayoutGenerator.generate(2, 2, 5L);
        RaidBuildBounds bounds = RaidBuildBounds.forLayout(2, 2, 16, 64, 4);
        List<RaidBlockEdit> edits = new ArrayList<>();
        edits.add(new RaidBlockEdit(1, 2, 3, Material.STONE_BRICKS));
        List<RaidChestSpec> chests = new ArrayList<>();
        chests.add(new RaidChestSpec(4, 65, 5, 6L, new RaidCell(0, 0), 0));

        RaidBuildPlan plan = new RaidBuildPlan(layout, bounds, bounds, edits, chests, 2, 1L, 2L);
        edits.clear();
        chests.clear();

        assertEquals(1, plan.edits().size());
        assertEquals(1, plan.chests().size());
        assertThrows(
                UnsupportedOperationException.class,
                () -> plan.edits().add(new RaidBlockEdit(0, 0, 0, Material.AIR)));
        assertThrows(
                UnsupportedOperationException.class,
                () -> plan.chests().add(new RaidChestSpec(0, 0, 0, 0L, new RaidCell(0, 0), 0)));
    }

    // ---------------------------------------------------------------- P3 floor filter parsing

    @Test
    void parseFloorFilterDefaultsToAllFloors() {
        assertEquals(
                new RaidCommand.FloorFilterResult.All(),
                RaidCommand.parseFloorFilter(null, 3));
        assertEquals(
                new RaidCommand.FloorFilterResult.All(),
                RaidCommand.parseFloorFilter(new String[0], 3));
        assertEquals(
                new RaidCommand.FloorFilterResult.All(),
                RaidCommand.parseFloorFilter(new String[] {"map"}, 3));
        assertEquals(
                new RaidCommand.FloorFilterResult.All(),
                RaidCommand.parseFloorFilter(new String[] {"map"}, 0),
                "an absent argument is ALL even when no floor is known yet");
        assertEquals(
                RaidCommand.FloorFilterResult.Status.ALL,
                RaidCommand.parseFloorFilter(new String[] {"map"}, 4).status());
    }

    @Test
    void parseFloorFilterConvertsOneBasedToZeroBased() {
        assertEquals(
                new RaidCommand.FloorFilterResult.Selected(0),
                RaidCommand.parseFloorFilter(new String[] {"map", "1"}, 3));
        assertEquals(
                new RaidCommand.FloorFilterResult.Selected(1),
                RaidCommand.parseFloorFilter(new String[] {"map", "2"}, 3));
        assertEquals(
                new RaidCommand.FloorFilterResult.Selected(2),
                RaidCommand.parseFloorFilter(new String[] {"map", "3"}, 3));
        assertEquals(
                new RaidCommand.FloorFilterResult.Selected(3),
                RaidCommand.parseFloorFilter(new String[] {"map", "4"}, 4));
        assertEquals(
                new RaidCommand.FloorFilterResult.Selected(0),
                RaidCommand.parseFloorFilter(new String[] {"map", "1"}, 2));
        assertEquals(
                RaidCommand.FloorFilterResult.Status.SELECTED,
                RaidCommand.parseFloorFilter(new String[] {"map", "2"}, 3).status());
    }

    @Test
    void parseFloorFilterRejectsInvalidFloors() {
        for (String raw : new String[] {"0", "-1", "4", "5", "abc", "", " ", "1.5", "+", "0x1"}) {
            assertEquals(
                    RaidCommand.FloorFilterResult.Status.INVALID,
                    RaidCommand.parseFloorFilter(new String[] {"map", raw}, 3).status(),
                    "expected INVALID for floor '" + raw + "'");
        }
        assertEquals(
                new RaidCommand.FloorFilterResult.Invalid(),
                RaidCommand.parseFloorFilter(new String[] {"map", "4"}, 3));
        assertEquals(
                new RaidCommand.FloorFilterResult.Invalid(),
                RaidCommand.parseFloorFilter(new String[] {"map", "0"}, 1));
        assertEquals(
                new RaidCommand.FloorFilterResult.Invalid(),
                RaidCommand.parseFloorFilter(new String[] {"map", "1"}, 0),
                "no floor can be selected when floorCount is below 1");
        assertEquals(
                new RaidCommand.FloorFilterResult.Invalid(),
                RaidCommand.parseFloorFilter(new String[] {"map", "1"}, -2));
        assertEquals(
                new RaidCommand.FloorFilterResult.Selected(0),
                RaidCommand.parseFloorFilter(new String[] {"map", "1"}, 1),
                "a one-floor raid still accepts floor 1");
    }

    // ---------------------------------------------------------------- P5 plan & command formatters

    @Test
    void buildPlanP5DeepCopiesMobSpawnsAndUniqueTemplateIds() {
        RaidLayout layout = RaidLayoutGenerator.generate(2, 2, 2, 8, 8, 256, 5L);
        RaidBuildBounds bounds = RaidBuildBounds.forLayout(2, 2, 8, 63, 4);
        List<RaidMobSpec> mobs = new ArrayList<>();
        mobs.add(
                new RaidMobSpec(
                        4, 64, 4, 0, 0, 0, 0, RaidMobArchetype.FACILITY_GUARD_ZOMBIE));
        Set<String> templates = new HashSet<>();
        templates.add("VAULT_FORGE_EXIT");
        templates.add("FACILITY_ENTRANCE_DOCK");

        RaidBuildPlan plan =
                new RaidBuildPlan(
                        layout,
                        bounds,
                        bounds,
                        List.of(bounds),
                        List.of(bounds),
                        List.of(bounds),
                        List.of(),
                        List.of(),
                        List.of(),
                        List.of(),
                        mobs,
                        templates,
                        2,
                        1L,
                        2L);
        mobs.clear();
        templates.clear();

        assertEquals(1, plan.mobSpawns().size());
        assertEquals(
                List.of("FACILITY_ENTRANCE_DOCK", "VAULT_FORGE_EXIT"),
                new ArrayList<>(plan.uniqueTemplateIds()));
        assertThrows(
                UnsupportedOperationException.class,
                () ->
                        plan.mobSpawns()
                                .add(
                                        new RaidMobSpec(
                                                1,
                                                64,
                                                1,
                                                0,
                                                0,
                                                0,
                                                0,
                                                RaidMobArchetype.ARCHIVE_HUSK)));
        assertThrows(
                UnsupportedOperationException.class,
                () -> plan.uniqueTemplateIds().add("EXTRA"));
    }

    @Test
    void commandP5FormatHelpersMatchStructuredOutputContract() {
        assertEquals("templates=19/39 mobs=12/34", RaidCommand.formatP5StatusSuffix(19, 12, 34));
        assertEquals("templates=0/39 mobs=0/0", RaidCommand.formatP5StatusSuffix(-1, -2, -3));

        RaidCell themed =
                new RaidCell(2, 1, 3, RaidFloorTheme.VAULT_FORGE, "VAULT_FORGE_LOOT_ROYAL_GUARD");
        assertEquals(
                "floor=2 cell=1,3 type=LOOT size=12x14 links=N,E theme=VAULT_FORGE"
                        + " template=VAULT_FORGE_LOOT_ROYAL_GUARD",
                RaidCommand.formatCellLine(
                        themed, RaidModuleType.LOOT, new RaidRoomSize(12, 14), "N,E"));
        assertEquals(
                "floor=0 cell=0,0 type=ENTRANCE size=16x16 links=S",
                RaidCommand.formatCellLine(
                        new RaidCell(0, 0, 0),
                        RaidModuleType.ENTRANCE,
                        new RaidRoomSize(16, 16),
                        "S"));

        assertEquals(
                "chest=10,64,20 floor=2 tier=TIER_4_ELITE_VAULT",
                RaidCommand.formatChestLine(
                        new RaidChestSpec(
                                10,
                                64,
                                20,
                                1L,
                                new RaidCell(2, 1, 3),
                                0,
                                RaidLootTier.TIER_4_ELITE_VAULT)));
        assertEquals(
                "chest=10,64,20 floor=0",
                RaidCommand.formatChestLine(
                        new RaidChestSpec(10, 64, 20, 1L, new RaidCell(0, 0, 0), 0)));

        assertEquals(
                "mob=520,64,30 floor=2 archetype=ELITE_VAULT_KNIGHT",
                RaidCommand.formatMobLine(
                        new RaidMobSpec(
                                520,
                                64,
                                30,
                                2,
                                1,
                                2,
                                0,
                                RaidMobArchetype.ELITE_VAULT_KNIGHT)));
    }
}
