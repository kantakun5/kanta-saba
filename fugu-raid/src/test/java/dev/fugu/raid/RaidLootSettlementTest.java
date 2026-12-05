package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * P4 timeout settlement math (patrol P1-08 / P2-02): unit-preserving {@code floor(total*ratio)}
 * selection, deterministic injection, per-slot bounds, snapshot metadata retention and
 * consolidation.
 */
final class RaidLootSettlementTest {
    private static List<RaidLootSettlement.LootSlot> amounts(int... amounts) {
        List<RaidLootSettlement.LootSlot> slots = new ArrayList<>(amounts.length);
        for (int i = 0; i < amounts.length; i++) {
            slots.add(new RaidLootSettlement.LootSlot(i, amounts[i]));
        }
        return slots;
    }

    private static int total(List<RaidLootSettlement.LootSlot> slots) {
        return slots.stream().mapToInt(RaidLootSettlement.LootSlot::amount).sum();
    }

    @Test
    void zeroOneTwoThreeTenAndOverSixtyFourUnitsAreConserved() {
        for (int total : new int[] {0, 1, 2, 3, 4, 10, 65}) {
            List<RaidLootSettlement.LootSlot> slots;
            if (total == 0) {
                slots = List.of();
            } else {
                slots = new ArrayList<>();
                for (int i = 0; i < total; i++) {
                    slots.add(new RaidLootSettlement.LootSlot(i, 1));
                }
            }
            RaidLootSettlement.TimeoutSplit split =
                    RaidLootSettlement.splitForTimeout(slots, 0.5, new Random(42L));
            assertEquals(total, split.totalUnits());
            assertEquals((int) Math.floor(total * 0.5), split.keptUnits());
            assertEquals(total - split.keptUnits(), split.lostUnits());
            assertEquals(split.totalUnits(), split.keptUnits() + split.lostUnits());
            int keptSum = split.keptBySlot().values().stream().mapToInt(Integer::intValue).sum();
            assertEquals(split.keptUnits(), keptSum);
            for (Map.Entry<Integer, Integer> entry : split.keptBySlot().entrySet()) {
                int source = slots.get(entry.getKey()).amount();
                assertTrue(entry.getValue() > 0, "kept entries are positive");
                assertTrue(
                        entry.getValue() <= source,
                        "slot " + entry.getKey() + " cannot keep more than it held");
            }
        }
    }

    @Test
    void multiSlotAmountsKeepExactlyFloorOfTheRatioPerUnit() {
        List<RaidLootSettlement.LootSlot> slots = amounts(3, 5, 10);
        assertEquals(18, total(slots));
        RaidLootSettlement.TimeoutSplit split =
                RaidLootSettlement.splitForTimeout(slots, 0.5, new Random(7L));
        assertEquals(18, split.totalUnits());
        assertEquals(9, split.keptUnits());
        assertEquals(9, split.lostUnits());
        assertEquals(9, split.keptBySlot().values().stream().mapToInt(Integer::intValue).sum());
    }

    @Test
    void ratioBoundariesKeepNoneOrEverything() {
        List<RaidLootSettlement.LootSlot> slots = amounts(2, 0, 4);
        RaidLootSettlement.TimeoutSplit none =
                RaidLootSettlement.splitForTimeout(slots, 0.0, new Random(1L));
        assertEquals(0, none.keptUnits());
        assertEquals(6, none.lostUnits());
        assertTrue(none.keptBySlot().isEmpty());
        assertEquals(0, none.keptFor(0));

        RaidLootSettlement.TimeoutSplit all =
                RaidLootSettlement.splitForTimeout(slots, 1.0, new Random(1L));
        assertEquals(6, all.keptUnits());
        assertEquals(0, all.lostUnits());
        assertEquals(2, all.keptFor(0));
        assertEquals(0, all.keptFor(1));
        assertEquals(4, all.keptFor(2));
    }

    @Test
    void invalidRatiosAreRejectedInsteadOfSilentlyCorruptingTotals() {
        List<RaidLootSettlement.LootSlot> slots = amounts(4);
        assertThrows(
                IllegalArgumentException.class,
                () -> RaidLootSettlement.splitForTimeout(slots, Double.NaN, new Random(1L)));
        assertThrows(
                IllegalArgumentException.class,
                () -> RaidLootSettlement.splitForTimeout(slots, -0.1, new Random(1L)));
        assertThrows(
                IllegalArgumentException.class,
                () -> RaidLootSettlement.splitForTimeout(slots, 1.1, new Random(1L)));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        RaidLootSettlement.splitForTimeout(
                                slots, Double.POSITIVE_INFINITY, new Random(1L)));
    }

    @Test
    void sameSeedIsDeterministic() {
        List<RaidLootSettlement.LootSlot> slots = amounts(10, 20, 30, 40);
        RaidLootSettlement.TimeoutSplit a =
                RaidLootSettlement.splitForTimeout(slots, 0.5, new Random(12345L));
        RaidLootSettlement.TimeoutSplit b =
                RaidLootSettlement.splitForTimeout(slots, 0.5, new Random(12345L));
        assertEquals(a, b);
    }

    @Test
    void everyIndividualUnitCanBeSelectedAcrossSeeds() {
        List<RaidLootSettlement.LootSlot> slots = amounts(1, 1, 1, 1);
        Map<Integer, Integer> picks = new HashMap<>();
        int draws = 2000;
        // Sequential integer seeds are notoriously correlated for the first Random.nextInt draw,
        // so feed well-distributed seeds from one master random generator instead.
        Random seedSource = new Random(20261129L);
        for (int draw = 0; draw < draws; draw++) {
            long seed = seedSource.nextLong();
            RaidLootSettlement.TimeoutSplit split =
                    RaidLootSettlement.splitForTimeout(slots, 0.5, new Random(seed));
            assertEquals(2, split.keptUnits());
            for (Integer slot : split.keptBySlot().keySet()) {
                picks.merge(slot, 1, Integer::sum);
            }
        }
        for (int slot = 0; slot < 4; slot++) {
            int count = picks.getOrDefault(slot, 0);
            assertTrue(count > 0, "slot " + slot + " was never selected; selection is not uniform");
            assertTrue(
                    count >= draws * 0.35 && count <= draws * 0.65,
                    "slot " + slot + " selection is skewed: " + count + "/" + draws);
        }
    }

    @Test
    void duplicateSlotIndicesStayWithinTheirCombinedAmount() {
        List<RaidLootSettlement.LootSlot> slots =
                List.of(
                        new RaidLootSettlement.LootSlot(0, 2),
                        new RaidLootSettlement.LootSlot(0, 1),
                        new RaidLootSettlement.LootSlot(1, 1));
        RaidLootSettlement.TimeoutSplit split =
                RaidLootSettlement.splitForTimeout(slots, 0.5, new Random(3L));
        assertEquals(4, split.totalUnits());
        assertEquals(2, split.keptUnits());
        assertTrue(split.keptFor(0) <= 3);
        assertTrue(split.keptFor(1) <= 1);
        assertEquals(2, split.keptFor(0) + split.keptFor(1));
    }

    @Test
    void totalsAboveIntegerMaxAreRejected() {
        List<RaidLootSettlement.LootSlot> slots =
                List.of(
                        new RaidLootSettlement.LootSlot(0, Integer.MAX_VALUE),
                        new RaidLootSettlement.LootSlot(1, 1));
        assertThrows(
                IllegalArgumentException.class,
                () -> RaidLootSettlement.splitForTimeout(slots, 0.5, new Random(1L)));
    }

    @Test
    void lootSlotRejectsNegativeAmounts() {
        assertThrows(
                IllegalArgumentException.class, () -> new RaidLootSettlement.LootSlot(0, -1));
    }

    @Test
    void splitSnapshotsPreservesKeysStackLimitsAndTotals() {
        List<RaidLootSettlement.ItemSnapshot> snapshots =
                List.of(
                        new RaidLootSettlement.ItemSnapshot("dirt", 64, 40),
                        new RaidLootSettlement.ItemSnapshot("dirt", 64, 30));
        RaidLootSettlement.SnapshotSplit split =
                RaidLootSettlement.splitSnapshots(snapshots, 0.5, new Random(9L));
        assertEquals(70, split.totalUnits());
        assertEquals(35, split.keptUnits());
        assertEquals(35, split.lostUnits());
        int keptSum =
                split.keptSnapshots().stream()
                        .mapToInt(RaidLootSettlement.ItemSnapshot::amount)
                        .sum();
        assertEquals(35, keptSum);
        for (RaidLootSettlement.ItemSnapshot kept : split.keptSnapshots()) {
            assertEquals("dirt", kept.stackKey());
            assertEquals(64, kept.maxStackSize());
            assertTrue(kept.amount() > 0 && kept.amount() <= 64);
        }
    }

    @Test
    void splitSnapshotsAtFullRatioConsolidatesIntoStackLimits() {
        List<RaidLootSettlement.ItemSnapshot> snapshots =
                List.of(
                        new RaidLootSettlement.ItemSnapshot("dirt", 64, 40),
                        new RaidLootSettlement.ItemSnapshot("dirt", 64, 30));
        RaidLootSettlement.SnapshotSplit split =
                RaidLootSettlement.splitSnapshots(snapshots, 1.0, new Random(9L));
        assertEquals(70, split.keptUnits());
        assertEquals(0, split.lostUnits());
        assertEquals(2, split.keptSnapshots().size(), "70 items need a 64 + 6 consolidation");
        assertEquals(64, split.keptSnapshots().get(0).amount());
        assertEquals(6, split.keptSnapshots().get(1).amount());
    }

    @Test
    void consolidateMergesMatchingKeysAndKeepsDistinctKeys() {
        List<RaidLootSettlement.ItemSnapshot> merged =
                RaidLootSettlement.consolidate(
                        List.of(
                                new RaidLootSettlement.ItemSnapshot("dirt", 64, 40),
                                new RaidLootSettlement.ItemSnapshot("dirt", 64, 30),
                                new RaidLootSettlement.ItemSnapshot("stone", 16, 20)));
        assertEquals(4, merged.size());
        assertEquals("dirt", merged.get(0).stackKey());
        assertEquals(64, merged.get(0).amount());
        assertEquals("dirt", merged.get(1).stackKey());
        assertEquals(6, merged.get(1).amount());
        assertEquals("stone", merged.get(2).stackKey());
        assertEquals(16, merged.get(2).amount());
        assertEquals("stone", merged.get(3).stackKey());
        assertEquals(4, merged.get(3).amount());
        assertEquals(16, merged.get(3).maxStackSize());
    }

    @Test
    void consolidateIgnoresNullAndEmptySnapshots() {
        List<RaidLootSettlement.ItemSnapshot> merged =
                RaidLootSettlement.consolidate(
                        List.of(
                                new RaidLootSettlement.ItemSnapshot("dirt", 64, 0),
                                new RaidLootSettlement.ItemSnapshot("dirt", 64, 5)));
        assertEquals(1, merged.size());
        assertEquals(5, merged.get(0).amount());
    }

    @Test
    void itemSnapshotsValidateTheirInvariants() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new RaidLootSettlement.ItemSnapshot("", 64, 1));
        assertThrows(
                IllegalArgumentException.class,
                () -> new RaidLootSettlement.ItemSnapshot("dirt", 0, 1));
        assertThrows(
                IllegalArgumentException.class,
                () -> new RaidLootSettlement.ItemSnapshot("dirt", 64, -1));
        RaidLootSettlement.ItemSnapshot snapshot =
                new RaidLootSettlement.ItemSnapshot("dirt", 64, 1);
        assertEquals("dirt", snapshot.stackKey());
        assertEquals(64, snapshot.maxStackSize());
        assertEquals(1, snapshot.amount());
    }

    @Test
    void timeoutSplitDefaultsNullMapAndReportsMissingSlotsAsZero() {
        RaidLootSettlement.TimeoutSplit split =
                new RaidLootSettlement.TimeoutSplit(4, 2, 2, null);
        assertTrue(split.keptBySlot().isEmpty());
        assertEquals(0, split.keptFor(3));
        assertEquals(4, split.totalUnits());
        assertEquals(2, split.keptUnits());
        assertEquals(2, split.lostUnits());
        assertFalse(split.keptBySlot().containsKey(3));
    }
}
