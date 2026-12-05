package dev.fugu.raid;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * R2-P0-02 / R2-P0-03 / R2-P2-01 pure settlement transaction tests: lossless transient
 * evacuation, atomic extraction rollback, unit-exact timeout split, contamination exclusion and
 * stable mailbox retry keys.
 */
final class RaidSettlementPlannerTest {
    private static final int SEED = 4242;

    private record Call(String type, String slotKey, String stackKey, int amount, int sourceSlot) {}

    private static final class RecordingMailbox implements RaidSettlementPlanner.MailboxPort {
        private final Predicate<String> success;
        private final List<Call> calls = new ArrayList<>();

        private RecordingMailbox(Predicate<String> success) {
            this.success = success;
        }

        @Override
        public boolean deliver(
                String type, String slotKey, String stackKey, int amount, int sourceSlot) {
            calls.add(new Call(type, slotKey, stackKey, amount, sourceSlot));
            return success.test(slotKey);
        }
    }

    private static RaidSettlementPlanner.SlotInput slot(
            int index,
            String slotKey,
            RaidSettlementPlanner.SlotArea area,
            RaidSettlementPlanner.ItemKind kind,
            String stackKey,
            int maxStack,
            int amount) {
        return new RaidSettlementPlanner.SlotInput(
                index, slotKey, area, kind, stackKey, maxStack, amount);
    }

    private static RaidSettlementPlanner.SlotMutation mutation(
            List<RaidSettlementPlanner.SlotMutation> mutations, int slotIndex) {
        return mutations.stream()
                .filter(mutation -> mutation.slotIndex() == slotIndex)
                .findFirst()
                .orElse(null);
    }

    private static void assertMutation(
            List<RaidSettlementPlanner.SlotMutation> mutations,
            int slotIndex,
            int newAmount,
            boolean clearTag) {
        RaidSettlementPlanner.SlotMutation mutation = mutation(mutations, slotIndex);
        assertNotNull(mutation, "missing mutation for slot " + slotIndex);
        assertEquals(newAmount, mutation.newAmount(), "slot " + slotIndex + " newAmount");
        assertEquals(clearTag, mutation.clearTag(), "slot " + slotIndex + " clearTag");
    }

    private static RaidSettlementPlanner.TransientMoveToStorage move(
            List<RaidSettlementPlanner.TransientMoveToStorage> moves, int slotIndex) {
        return moves.stream()
                .filter(move -> move.sourceSlotIndex() == slotIndex)
                .findFirst()
                .orElse(null);
    }

    private static int sumQueued(List<RaidSettlementPlanner.QueuedItem> queued) {
        return queued.stream().mapToInt(RaidSettlementPlanner.QueuedItem::amount).sum();
    }

    private static int sumMoves(List<RaidSettlementPlanner.TransientMoveToStorage> moves) {
        return moves.stream().mapToInt(RaidSettlementPlanner.TransientMoveToStorage::amountToStore).sum();
    }

    private static int sumMutations(List<RaidSettlementPlanner.SlotMutation> mutations) {
        return mutations.stream().mapToInt(RaidSettlementPlanner.SlotMutation::newAmount).sum();
    }

    private static int storageSum(List<RaidSettlementPlanner.StorageSnapshotSlot> storage) {
        return storage.stream().mapToInt(RaidSettlementPlanner.StorageSnapshotSlot::amount).sum();
    }

    // ==================================================== R2-P0-02 planStrip

    private static List<RaidSettlementPlanner.SlotInput> stripInputs() {
        List<RaidSettlementPlanner.SlotInput> inputs = new ArrayList<>();
        for (int i = 0; i < 36; i++) {
            inputs.add(
                    slot(
                            i,
                            "slot" + i,
                            RaidSettlementPlanner.SlotArea.STORAGE,
                            RaidSettlementPlanner.ItemKind.SELF_OWNED,
                            "s" + i,
                            1,
                            1));
        }
        for (int i = 0; i < 4; i++) {
            inputs.add(
                    slot(
                            36 + i,
                            "slot" + (36 + i),
                            RaidSettlementPlanner.SlotArea.EQUIPMENT,
                            RaidSettlementPlanner.ItemKind.SELF_OWNED,
                            "e" + i,
                            1,
                            1));
        }
        inputs.add(
                slot(
                        40,
                        "slot40",
                        RaidSettlementPlanner.SlotArea.EQUIPMENT,
                        RaidSettlementPlanner.ItemKind.SELF_OWNED,
                        "off",
                        1,
                        1));
        inputs.add(
                slot(
                        41,
                        "slot41",
                        RaidSettlementPlanner.SlotArea.CURSOR,
                        RaidSettlementPlanner.ItemKind.SELF_OWNED,
                        "cur",
                        1,
                        5));
        inputs.add(
                slot(
                        -101,
                        "craft1",
                        RaidSettlementPlanner.SlotArea.CRAFTING,
                        RaidSettlementPlanner.ItemKind.SELF_OWNED,
                        "cr1",
                        1,
                        3));
        inputs.add(
                slot(
                        -102,
                        "craft2",
                        RaidSettlementPlanner.SlotArea.CRAFTING,
                        RaidSettlementPlanner.ItemKind.SELF_OWNED,
                        "cr2",
                        1,
                        2));
        inputs.add(
                slot(
                        -103,
                        "craft3",
                        RaidSettlementPlanner.SlotArea.CRAFTING,
                        RaidSettlementPlanner.ItemKind.CURRENT_RAID_LOOT,
                        "loot",
                        64,
                        4));
        inputs.add(
                slot(
                        -104,
                        "craft4",
                        RaidSettlementPlanner.SlotArea.CRAFTING,
                        RaidSettlementPlanner.ItemKind.FOREIGN_OR_ORPHAN_LOOT,
                        "bad",
                        64,
                        6));
        return inputs;
    }

    private static void assertLosslessStrip(RaidSettlementPlanner.StripPlan plan) {
        List<RaidSettlementPlanner.SlotInput> inputs = stripInputs();

        assertEquals(10, plan.lostLootUnits(), "both transient loot stacks must be destroyed");
        assertTrue(plan.lootDeletions().isEmpty(), "no non-transient loot existed");
        assertEquals(0, plan.mailedOverworldUnits(), "mailbox is null, so overflow is queued");
        assertTrue(plan.selfToStorage().isEmpty(), "storage is full, so nothing can be stored");

        assertEquals(3, plan.overworldOverflow().size());
        assertEquals(10, sumQueued(plan.overworldOverflow()));
        assertEquals(
                Set.of(41, -101, -102),
                plan.overworldOverflow().stream()
                        .map(RaidSettlementPlanner.QueuedItem::sourceSlotIndex)
                        .collect(Collectors.toSet()));

        assertEquals(5, plan.transientClears().size());
        for (RaidSettlementPlanner.SlotMutation clear : plan.transientClears()) {
            assertEquals(0, clear.newAmount(), "every transient slot is emptied");
            boolean loot = clear.slotIndex() == -103 || clear.slotIndex() == -104;
            assertEquals(loot, clear.clearTag(), "only loot transient clears strip PDC tags");
        }

        assertEquals(36, plan.finalStorage().size());
        assertEquals(36, storageSum(plan.finalStorage()), "self storage is unchanged");
        for (RaidSettlementPlanner.StorageSnapshotSlot snapshot : plan.finalStorage()) {
            assertEquals(RaidSettlementPlanner.ItemKind.SELF_OWNED, snapshot.kind());
            assertEquals(1, snapshot.amount());
        }

        int selfBefore =
                inputs.stream()
                        .filter(input -> input.kind() == RaidSettlementPlanner.ItemKind.SELF_OWNED)
                        .mapToInt(RaidSettlementPlanner.SlotInput::amount)
                        .sum();
        int equipmentSelf =
                inputs.stream()
                        .filter(
                                input ->
                                        input.kind()
                                                        == RaidSettlementPlanner.ItemKind
                                                                .SELF_OWNED
                                                && input.area()
                                                        == RaidSettlementPlanner.SlotArea
                                                                .EQUIPMENT)
                        .mapToInt(RaidSettlementPlanner.SlotInput::amount)
                        .sum();
        assertEquals(51, selfBefore);
        assertEquals(
                selfBefore,
                storageSum(plan.finalStorage())
                        + equipmentSelf
                        + sumQueued(plan.overworldOverflow()),
                "storage + armor/offhand + overworldOverflow must equal the pre-strip self total");
    }

    @Test
    void planStripEvacuatesTransientSelfWithoutLosingASingleItem() {
        for (String type : new String[] {"death", "quit", "shutdown", "leave"}) {
            RaidSettlementPlanner.StripPlan plan =
                    RaidSettlementPlanner.planStrip(type, stripInputs(), null);
            assertLosslessStrip(plan);
        }
    }

    // ==================================================== R2-P0-03 planExtract

    private static List<RaidSettlementPlanner.SlotInput> extractInputsWithFreeStorage() {
        return List.of(
                slot(
                        0,
                        "slot0",
                        RaidSettlementPlanner.SlotArea.STORAGE,
                        RaidSettlementPlanner.ItemKind.CURRENT_RAID_LOOT,
                        "l0",
                        64,
                        2),
                slot(
                        1,
                        "slot1",
                        RaidSettlementPlanner.SlotArea.STORAGE,
                        RaidSettlementPlanner.ItemKind.SELF_OWNED,
                        "self1",
                        64,
                        5),
                slot(
                        41,
                        "slot41",
                        RaidSettlementPlanner.SlotArea.CURSOR,
                        RaidSettlementPlanner.ItemKind.CURRENT_RAID_LOOT,
                        "c0",
                        64,
                        5),
                slot(
                        -101,
                        "craft1",
                        RaidSettlementPlanner.SlotArea.CRAFTING,
                        RaidSettlementPlanner.ItemKind.CURRENT_RAID_LOOT,
                        "c0",
                        64,
                        3),
                slot(
                        -102,
                        "craft2",
                        RaidSettlementPlanner.SlotArea.CRAFTING,
                        RaidSettlementPlanner.ItemKind.FOREIGN_OR_ORPHAN_LOOT,
                        "bad",
                        64,
                        2));
    }

    @Test
    void planExtractFitsTransientLootIntoFreeStorageWithoutMailbox() {
        RecordingMailbox mailbox = new RecordingMailbox(slotKey -> true);
        RaidSettlementPlanner.ExtractPlan plan =
                RaidSettlementPlanner.planExtract(extractInputsWithFreeStorage(), mailbox);

        assertTrue(plan.committed());
        assertFalse(plan.rollbackToActive());
        assertEquals(10, plan.lootUnits());
        assertEquals(0, plan.mailedLootUnits());
        assertEquals(0, plan.mailedOverworldUnits());
        assertTrue(mailbox.calls.isEmpty(), "free storage must not use the mailbox");
        assertTrue(plan.overworldOverflow().isEmpty());

        assertEquals(1, plan.nonTransientMutations().size());
        assertMutation(plan.nonTransientMutations(), 0, 2, true);

        assertEquals(2, plan.transientToStorage().size());
        RaidSettlementPlanner.TransientMoveToStorage cursor = move(plan.transientToStorage(), 41);
        assertNotNull(cursor);
        assertEquals(5, cursor.amountToStore());
        assertTrue(cursor.untag());
        RaidSettlementPlanner.TransientMoveToStorage craft = move(plan.transientToStorage(), -101);
        assertNotNull(craft);
        assertEquals(3, craft.amountToStore());
        assertTrue(craft.untag());

        assertEquals(3, plan.transientUpdates().size());
        assertMutation(plan.transientUpdates(), 41, 0, true);
        assertMutation(plan.transientUpdates(), -101, 0, true);
        assertMutation(plan.transientUpdates(), -102, 0, true);

        assertEquals(36, plan.finalStorage().size());
        RaidSettlementPlanner.StorageSnapshotSlot slot0 = plan.finalStorage().get(0);
        assertEquals(RaidSettlementPlanner.ItemKind.SELF_OWNED, slot0.kind(), "tag removed");
        assertEquals(2, slot0.amount());
        assertEquals(5, plan.finalStorage().get(1).amount());
        assertTrue(
                plan.finalStorage().stream()
                        .anyMatch(
                                snapshot ->
                                        "c0".equals(snapshot.stackKey())
                                                && snapshot.amount() == 8
                                                && snapshot.kind()
                                                        == RaidSettlementPlanner.ItemKind
                                                                .SELF_OWNED),
                "cursor + crafting loot must merge into untagged storage loot");
        assertEquals(15, storageSum(plan.finalStorage()), "self5 + loot10");
    }

    private static List<RaidSettlementPlanner.SlotInput> extractInputsWithFullStorage() {
        List<RaidSettlementPlanner.SlotInput> inputs = new ArrayList<>();
        for (int i = 0; i < 36; i++) {
            inputs.add(
                    slot(
                            i,
                            "slot" + i,
                            RaidSettlementPlanner.SlotArea.STORAGE,
                            RaidSettlementPlanner.ItemKind.SELF_OWNED,
                            "s" + i,
                            1,
                            1));
        }
        inputs.add(
                slot(
                        41,
                        "slot41",
                        RaidSettlementPlanner.SlotArea.CURSOR,
                        RaidSettlementPlanner.ItemKind.CURRENT_RAID_LOOT,
                        "cur",
                        64,
                        4));
        inputs.add(
                slot(
                        -101,
                        "craft1",
                        RaidSettlementPlanner.SlotArea.CRAFTING,
                        RaidSettlementPlanner.ItemKind.CURRENT_RAID_LOOT,
                        "cr1",
                        64,
                        6));
        return inputs;
    }

    @Test
    void planExtractMailsEveryOverflowWhenStorageIsFull() {
        RecordingMailbox mailbox = new RecordingMailbox(slotKey -> true);
        RaidSettlementPlanner.ExtractPlan plan =
                RaidSettlementPlanner.planExtract(extractInputsWithFullStorage(), mailbox);

        assertTrue(plan.committed());
        assertFalse(plan.rollbackToActive());
        assertEquals(10, plan.lootUnits());
        assertEquals(10, plan.mailedLootUnits());
        assertEquals(0, plan.mailedOverworldUnits());
        assertTrue(plan.nonTransientMutations().isEmpty());
        assertTrue(plan.transientToStorage().isEmpty());
        assertTrue(plan.overworldOverflow().isEmpty());
        assertMutation(plan.transientUpdates(), 41, 0, true);
        assertMutation(plan.transientUpdates(), -101, 0, true);
        assertEquals(36, storageSum(plan.finalStorage()));

        assertEquals(2, mailbox.calls.size());
        Call cursor = mailbox.calls.get(0);
        assertEquals("extract", cursor.type());
        assertEquals("slot41", cursor.slotKey());
        assertEquals("cur", cursor.stackKey());
        assertEquals(4, cursor.amount());
        assertEquals(41, cursor.sourceSlot());
        Call craft = mailbox.calls.get(1);
        assertEquals("extract", craft.type());
        assertEquals("craft1", craft.slotKey());
        assertEquals("cr1", craft.stackKey());
        assertEquals(6, craft.amount());
        assertEquals(-101, craft.sourceSlot());
    }

    private static List<RaidSettlementPlanner.SlotInput> extractInputsPartialFailure() {
        List<RaidSettlementPlanner.SlotInput> inputs = new ArrayList<>();
        for (int i = 0; i < 35; i++) {
            inputs.add(
                    slot(
                            i,
                            "slot" + i,
                            RaidSettlementPlanner.SlotArea.STORAGE,
                            RaidSettlementPlanner.ItemKind.SELF_OWNED,
                            "s" + i,
                            1,
                            1));
        }
        inputs.add(
                slot(
                        35,
                        "slot35",
                        RaidSettlementPlanner.SlotArea.STORAGE,
                        RaidSettlementPlanner.ItemKind.CURRENT_RAID_LOOT,
                        "l35",
                        64,
                        3));
        inputs.add(
                slot(
                        41,
                        "slot41",
                        RaidSettlementPlanner.SlotArea.CURSOR,
                        RaidSettlementPlanner.ItemKind.CURRENT_RAID_LOOT,
                        "cur",
                        64,
                        4));
        inputs.add(
                slot(
                        -101,
                        "craft1",
                        RaidSettlementPlanner.SlotArea.CRAFTING,
                        RaidSettlementPlanner.ItemKind.CURRENT_RAID_LOOT,
                        "cr1",
                        64,
                        6));
        return inputs;
    }

    @Test
    void planExtractPartialMailboxFailureRollsBackWithoutStrippingAnyTag() {
        RecordingMailbox mailbox =
                new RecordingMailbox("slot41"::equals);
        RaidSettlementPlanner.ExtractPlan plan =
                RaidSettlementPlanner.planExtract(extractInputsPartialFailure(), mailbox);

        assertFalse(plan.committed(), "any mailbox failure must abort the commit");
        assertTrue(plan.rollbackToActive());
        assertEquals(4, plan.lootUnits(), "only the delivered overflow is acknowledged");
        assertEquals(4, plan.mailedLootUnits());
        assertEquals(0, plan.mailedOverworldUnits());

        assertTrue(
                plan.nonTransientMutations().isEmpty(),
                "0..40 loot must keep its PDC tag while the extraction is rolled back");
        assertTrue(plan.transientToStorage().isEmpty());

        // Only the successful cursor slot is reduced by its mailed overflow; craft1 is untouched.
        assertEquals(1, plan.transientUpdates().size());
        assertMutation(plan.transientUpdates(), 41, 0, false);
        assertNull(mutation(plan.transientUpdates(), -101));

        RaidSettlementPlanner.StorageSnapshotSlot storageLoot = plan.finalStorage().get(35);
        assertEquals(
                RaidSettlementPlanner.ItemKind.CURRENT_RAID_LOOT,
                storageLoot.kind(),
                "storage loot must remain tagged during rollback");
        assertEquals(3, storageLoot.amount());
        assertEquals(38, storageSum(plan.finalStorage()));

        assertEquals(2, mailbox.calls.size());
        assertEquals(41, mailbox.calls.get(0).sourceSlot());
        assertEquals(4, mailbox.calls.get(0).amount());
        assertEquals(-101, mailbox.calls.get(1).sourceSlot());
        assertEquals(6, mailbox.calls.get(1).amount());

        // inventory(storage loot 3 + failed craft 6 + cursor 0) + mailbox(4) == totalBefore(13).
        int totalBefore = 3 + 4 + 6;
        int cursorAfter = mutation(plan.transientUpdates(), 41).newAmount();
        int craftAfter = 6;
        assertEquals(totalBefore, 3 + cursorAfter + craftAfter + plan.mailedLootUnits());
    }

    @Test
    void planExtractAllMailboxFailuresKeepBothTransientStacksTagged() {
        RecordingMailbox mailbox = new RecordingMailbox(slotKey -> false);
        RaidSettlementPlanner.ExtractPlan plan =
                RaidSettlementPlanner.planExtract(extractInputsPartialFailure(), mailbox);

        assertFalse(plan.committed());
        assertTrue(plan.rollbackToActive());
        assertEquals(0, plan.lootUnits());
        assertEquals(0, plan.mailedLootUnits());
        assertTrue(plan.nonTransientMutations().isEmpty());
        assertTrue(plan.transientToStorage().isEmpty());
        assertTrue(plan.transientUpdates().isEmpty(), "no source slot may be cleared");

        assertEquals(
                RaidSettlementPlanner.ItemKind.CURRENT_RAID_LOOT,
                plan.finalStorage().get(35).kind());
        assertEquals(3, plan.finalStorage().get(35).amount());
        assertEquals(2, mailbox.calls.size());
        assertEquals(
                13,
                3 + 4 + 6 + plan.mailedLootUnits(),
                "storage loot + cursor + crafting + mailbox must be conserved");
    }

    // ==================================================== R2-P0-03 planTimeout

    private static List<RaidSettlementPlanner.SlotInput> timeoutInputs() {
        List<RaidSettlementPlanner.SlotInput> inputs = new ArrayList<>();
        for (int i = 0; i < 36; i++) {
            inputs.add(
                    slot(
                            i,
                            "slot" + i,
                            RaidSettlementPlanner.SlotArea.STORAGE,
                            RaidSettlementPlanner.ItemKind.SELF_OWNED,
                            "s" + i,
                            1,
                            1));
        }
        for (int i = 0; i < 4; i++) {
            inputs.add(
                    slot(
                            36 + i,
                            "slot" + (36 + i),
                            RaidSettlementPlanner.SlotArea.EQUIPMENT,
                            RaidSettlementPlanner.ItemKind.CURRENT_RAID_LOOT,
                            "e" + i,
                            1,
                            1));
        }
        inputs.add(
                slot(
                        40,
                        "slot40",
                        RaidSettlementPlanner.SlotArea.EQUIPMENT,
                        RaidSettlementPlanner.ItemKind.CURRENT_RAID_LOOT,
                        "off",
                        1,
                        1));
        inputs.add(
                slot(
                        41,
                        "slot41",
                        RaidSettlementPlanner.SlotArea.CURSOR,
                        RaidSettlementPlanner.ItemKind.CURRENT_RAID_LOOT,
                        "cur",
                        64,
                        40));
        inputs.add(
                slot(
                        -101,
                        "craft1",
                        RaidSettlementPlanner.SlotArea.CRAFTING,
                        RaidSettlementPlanner.ItemKind.CURRENT_RAID_LOOT,
                        "cr1",
                        64,
                        40));
        inputs.add(
                slot(
                        -102,
                        "craft2",
                        RaidSettlementPlanner.SlotArea.CRAFTING,
                        RaidSettlementPlanner.ItemKind.FOREIGN_OR_ORPHAN_LOOT,
                        "bad1",
                        64,
                        3));
        inputs.add(
                slot(
                        -103,
                        "craft3",
                        RaidSettlementPlanner.SlotArea.CRAFTING,
                        RaidSettlementPlanner.ItemKind.FOREIGN_OR_ORPHAN_LOOT,
                        "bad2",
                        64,
                        1));
        return inputs;
    }

    private static RaidLootSettlement.TimeoutSplit timeoutSplit() {
        List<RaidLootSettlement.LootSlot> slots = new ArrayList<>();
        for (int slot : new int[] {36, 37, 38, 39, 40}) {
            slots.add(new RaidLootSettlement.LootSlot(slot, 1));
        }
        slots.add(new RaidLootSettlement.LootSlot(41, 40));
        slots.add(new RaidLootSettlement.LootSlot(-101, 40));
        return RaidLootSettlement.splitForTimeout(slots, 0.5, new Random(SEED));
    }

    private static int keptEquipment(RaidLootSettlement.TimeoutSplit split) {
        return split.keptFor(36)
                + split.keptFor(37)
                + split.keptFor(38)
                + split.keptFor(39)
                + split.keptFor(40);
    }

    private static void assertTimeoutCommon(RaidSettlementPlanner.TimeoutPlan plan) {
        RaidLootSettlement.TimeoutSplit split = timeoutSplit();
        assertEquals(85, plan.totalLootUnits(), "foreign contamination is excluded");
        assertEquals(42, plan.keptLootUnits());
        assertEquals(43, plan.lostLootUnits());
        assertEquals(plan.totalLootUnits(), plan.keptLootUnits() + plan.lostLootUnits());
        assertEquals(split.keptUnits(), plan.keptLootUnits());
        assertEquals(split.lostUnits(), plan.lostLootUnits());

        assertEquals(5, plan.nonTransientMutations().size());
        for (int slot = 36; slot <= 40; slot++) {
            assertMutation(plan.nonTransientMutations(), slot, split.keptFor(slot), true);
        }

        // Cursor/crafting always leave the transient slots; kept units go to mailbox/retry.
        assertEquals(4, plan.transientClears().size());
        assertMutation(plan.transientClears(), 41, 0, true);
        assertMutation(plan.transientClears(), -101, 0, true);
        // Foreign run IDs are never kept.
        assertMutation(plan.transientClears(), -102, 0, true);
        assertMutation(plan.transientClears(), -103, 0, true);
        assertNull(mutation(plan.nonTransientMutations(), -102));
        assertNull(mutation(plan.nonTransientMutations(), -103));

        assertTrue(plan.transientToStorage().isEmpty(), "storage is full, so no kept unit fits");
        assertEquals(36, plan.finalStorage().size());
        assertEquals(36, storageSum(plan.finalStorage()));

        int keptInInventory = sumMutations(plan.nonTransientMutations());
        assertEquals(keptEquipment(split), keptInInventory);
        int keptTransient = split.keptFor(41) + split.keptFor(-101);
        assertEquals(
                42,
                keptInInventory + keptTransient,
                "split must account for every kept unit exactly once");
        assertEquals(17, split.keptFor(41));
        assertEquals(23, split.keptFor(-101));
    }

    @Test
    void planTimeoutMailboxSuccessConservesEveryKeptUnit() {
        RecordingMailbox mailbox = new RecordingMailbox(slotKey -> true);
        RaidSettlementPlanner.TimeoutPlan plan =
                RaidSettlementPlanner.planTimeout(
                        timeoutInputs(), 0.5, new Random(SEED), mailbox);

        assertTimeoutCommon(plan);
        assertTrue(plan.pendingMailboxRetries().isEmpty());
        assertEquals(40, plan.mailedLootUnits());
        assertEquals(0, plan.mailedOverworldUnits());
        assertTrue(plan.overworldOverflow().isEmpty());

        assertEquals(2, mailbox.calls.size());
        for (Call call : mailbox.calls) {
            assertEquals("timeout", call.type());
            assertTrue(
                    call.slotKey().equals("slot41") || call.slotKey().equals("craft1"),
                    call.slotKey());
            if (call.sourceSlot() == 41) {
                assertEquals(17, call.amount());
            } else {
                assertEquals(-101, call.sourceSlot());
                assertEquals(23, call.amount());
            }
        }
        assertEquals(
                42,
                sumMutations(plan.nonTransientMutations()) + plan.mailedLootUnits(),
                "keptInInventory + mailboxDelivered == floor(totalValid*ratio)");
    }

    @Test
    void planTimeoutMailboxFailureQueuesOnlyApprovedKeptOverflow() {
        RecordingMailbox mailbox = new RecordingMailbox(slotKey -> false);
        RaidSettlementPlanner.TimeoutPlan plan =
                RaidSettlementPlanner.planTimeout(
                        timeoutInputs(), 0.5, new Random(SEED), mailbox);

        assertTimeoutCommon(plan);
        assertEquals(0, plan.mailedLootUnits());
        assertEquals(40, sumQueued(plan.pendingMailboxRetries()));
        assertEquals(2, plan.pendingMailboxRetries().size());
        assertEquals(
                Set.of("slot41", "craft1"),
                plan.pendingMailboxRetries().stream()
                        .map(RaidSettlementPlanner.QueuedItem::slotKey)
                        .collect(Collectors.toSet()));
        for (RaidSettlementPlanner.QueuedItem queued : plan.pendingMailboxRetries()) {
            if (queued.sourceSlotIndex() == 41) {
                assertEquals(17, queued.amount());
            } else {
                assertEquals(-101, queued.sourceSlotIndex());
                assertEquals(23, queued.amount());
            }
            assertTrue(queued.amount() > 0);
        }
        assertEquals(2, mailbox.calls.size());

        assertEquals(
                42,
                sumMutations(plan.nonTransientMutations())
                        + sumQueued(plan.pendingMailboxRetries()),
                "keptInInventory + pendingRetries == floor(totalValid*ratio)");
        assertEquals(42 + 43, plan.totalLootUnits());
    }
}
