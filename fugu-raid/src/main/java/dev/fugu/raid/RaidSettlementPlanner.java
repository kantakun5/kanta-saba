package dev.fugu.raid;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Random;

/**
 * Pure-Java settlement transaction planner for R2-P0-02 and R2-P0-03:
 * guarantees lossless self-owned transient (cursor/crafting) evacuation, atomic extraction
 * mailbox rollback on any failure, immediate unselected deletion on timeout, and unit conservation.
 */
public final class RaidSettlementPlanner {
    private static final int STORAGE_SIZE = 36;

    private RaidSettlementPlanner() {}

    public enum SlotArea {
        STORAGE,
        EQUIPMENT,
        CURSOR,
        CRAFTING
    }

    public enum ItemKind {
        EMPTY,
        SELF_OWNED,
        CURRENT_RAID_LOOT,
        FOREIGN_OR_ORPHAN_LOOT
    }

    public record SlotInput(
            int slotIndex,
            String slotKey,
            SlotArea area,
            ItemKind kind,
            String stackKey,
            int maxStackSize,
            int amount) {
        public SlotInput {
            if (slotKey == null || slotKey.isBlank()) {
                throw new IllegalArgumentException("slotKey must not be blank");
            }
            Objects.requireNonNull(area, "area");
            Objects.requireNonNull(kind, "kind");
            if (maxStackSize < 1) {
                throw new IllegalArgumentException("maxStackSize must be >= 1");
            }
            if (amount < 0) {
                throw new IllegalArgumentException("amount must be >= 0");
            }
        }
    }

    @FunctionalInterface
    public interface MailboxPort {
        boolean deliver(
                String settlementType,
                String slotKey,
                String stackKey,
                int amount,
                int sourceSlotIndex);
    }

    public record SlotMutation(
            int slotIndex, String slotKey, SlotArea area, int newAmount, boolean clearTag) {}

    public record TransientMoveToStorage(
            int sourceSlotIndex,
            String sourceSlotKey,
            SlotArea area,
            int amountToStore,
            boolean untag) {}

    public record QueuedItem(
            int sourceSlotIndex,
            String slotKey,
            String stackKey,
            int maxStackSize,
            int amount) {}

    public record StorageSnapshotSlot(
            int slotIndex, ItemKind kind, String stackKey, int maxStackSize, int amount) {}

    public record StripPlan(
            int lostLootUnits,
            int mailedOverworldUnits,
            List<SlotMutation> lootDeletions,
            List<TransientMoveToStorage> selfToStorage,
            List<SlotMutation> transientClears,
            List<QueuedItem> overworldOverflow,
            List<StorageSnapshotSlot> finalStorage) {}

    public record ExtractPlan(
            boolean committed,
            boolean rollbackToActive,
            int lootUnits,
            int mailedLootUnits,
            int mailedOverworldUnits,
            List<SlotMutation> nonTransientMutations,
            List<TransientMoveToStorage> transientToStorage,
            List<SlotMutation> transientUpdates,
            List<QueuedItem> overworldOverflow,
            List<StorageSnapshotSlot> finalStorage) {}

    public record TimeoutPlan(
            int totalLootUnits,
            int keptLootUnits,
            int lostLootUnits,
            int mailedLootUnits,
            int mailedOverworldUnits,
            List<SlotMutation> nonTransientMutations,
            List<TransientMoveToStorage> transientToStorage,
            List<SlotMutation> transientClears,
            List<QueuedItem> pendingMailboxRetries,
            List<QueuedItem> overworldOverflow,
            List<StorageSnapshotSlot> finalStorage) {}

    public static StripPlan planStrip(
            String settlementType, List<SlotInput> inputs, MailboxPort mailbox) {
        Objects.requireNonNull(inputs, "inputs");
        String type =
                (settlementType == null || settlementType.isBlank()) ? "death" : settlementType;
        StorageSim sim = new StorageSim();
        List<SlotMutation> lootDeletions = new ArrayList<>();
        List<SlotMutation> transientClears = new ArrayList<>();
        List<SlotInput> transientSelf = new ArrayList<>();
        int lostLootUnits = 0;

        for (SlotInput input : inputs) {
            if (input == null) {
                continue;
            }
            if (input.kind() == ItemKind.CURRENT_RAID_LOOT
                    || input.kind() == ItemKind.FOREIGN_OR_ORPHAN_LOOT) {
                if (input.amount() > 0) {
                    lostLootUnits += input.amount();
                }
                if (input.area() == SlotArea.CURSOR || input.area() == SlotArea.CRAFTING) {
                    transientClears.add(
                            new SlotMutation(input.slotIndex(), input.slotKey(), input.area(), 0, true));
                } else {
                    lootDeletions.add(
                            new SlotMutation(input.slotIndex(), input.slotKey(), input.area(), 0, true));
                }
            } else if (input.kind() == ItemKind.SELF_OWNED && input.amount() > 0) {
                if (input.area() == SlotArea.STORAGE) {
                    sim.setInitial(input);
                } else if (input.area() == SlotArea.CURSOR || input.area() == SlotArea.CRAFTING) {
                    transientSelf.add(input);
                }
            }
        }

        List<TransientMoveToStorage> selfToStorage = new ArrayList<>();
        List<QueuedItem> overworldOverflow = new ArrayList<>();
        int mailedOverworldUnits = 0;
        int owIdx = 0;
        for (SlotInput self : transientSelf) {
            int overflow = sim.add(self.stackKey(), self.maxStackSize(), self.amount());
            int fit = self.amount() - overflow;
            if (fit > 0) {
                selfToStorage.add(
                        new TransientMoveToStorage(
                                self.slotIndex(), self.slotKey(), self.area(), fit, false));
            }
            if (overflow > 0) {
                String owKey = "ow_" + owIdx++;
                boolean mailed =
                        mailbox != null
                                && mailbox.deliver(
                                        type,
                                        owKey,
                                        self.stackKey(),
                                        overflow,
                                        self.slotIndex());
                if (mailed) {
                    mailedOverworldUnits += overflow;
                } else {
                    overworldOverflow.add(
                            new QueuedItem(
                                    self.slotIndex(),
                                    owKey,
                                    self.stackKey(),
                                    self.maxStackSize(),
                                    overflow));
                }
            }
            transientClears.add(
                    new SlotMutation(self.slotIndex(), self.slotKey(), self.area(), 0, false));
        }

        return new StripPlan(
                lostLootUnits,
                mailedOverworldUnits,
                List.copyOf(lootDeletions),
                List.copyOf(selfToStorage),
                List.copyOf(transientClears),
                List.copyOf(overworldOverflow),
                sim.snapshot());
    }

    public static ExtractPlan planExtract(List<SlotInput> inputs, MailboxPort mailbox) {
        Objects.requireNonNull(inputs, "inputs");
        StorageSim commitSim = new StorageSim();
        StorageSim initialSim = new StorageSim();
        List<SlotInput> nonTransientLoot = new ArrayList<>();
        List<SlotInput> nonTransientForeign = new ArrayList<>();
        List<SlotInput> transientLoot = new ArrayList<>();
        List<SlotInput> transientForeign = new ArrayList<>();
        List<SlotInput> transientSelf = new ArrayList<>();

        for (SlotInput input : inputs) {
            if (input == null) {
                continue;
            }
            if (input.area() == SlotArea.STORAGE) {
                initialSim.setInitial(input);
                if (input.kind() == ItemKind.SELF_OWNED) {
                    commitSim.setInitial(input);
                } else if (input.kind() == ItemKind.CURRENT_RAID_LOOT && input.amount() > 0) {
                    commitSim.setInitialAsUntagged(input);
                }
            }
            if (input.amount() <= 0 || input.kind() == ItemKind.EMPTY) {
                continue;
            }
            boolean isTransient =
                    input.area() == SlotArea.CURSOR || input.area() == SlotArea.CRAFTING;
            switch (input.kind()) {
                case CURRENT_RAID_LOOT -> {
                    if (isTransient) {
                        transientLoot.add(input);
                    } else {
                        nonTransientLoot.add(input);
                    }
                }
                case FOREIGN_OR_ORPHAN_LOOT -> {
                    if (isTransient) {
                        transientForeign.add(input);
                    } else {
                        nonTransientForeign.add(input);
                    }
                }
                case SELF_OWNED -> {
                    if (isTransient) {
                        transientSelf.add(input);
                    }
                }
                case EMPTY -> {}
            }
        }

        record AssessedLoot(SlotInput input, int fitAmount, int overflowAmount) {}
        List<AssessedLoot> assessments = new ArrayList<>(transientLoot.size());
        for (SlotInput loot : transientLoot) {
            int overflow = commitSim.add(loot.stackKey(), loot.maxStackSize(), loot.amount());
            int fit = loot.amount() - overflow;
            assessments.add(new AssessedLoot(loot, fit, overflow));
        }

        boolean anyMailboxFailure = false;
        int mailedLootUnits = 0;
        List<SlotMutation> rollbackClears = new ArrayList<>();
        List<TransientMoveToStorage> committedTransientMoves = new ArrayList<>();
        List<SlotMutation> committedTransientClears = new ArrayList<>();

        for (AssessedLoot item : assessments) {
            SlotInput entry = item.input();
            if (item.overflowAmount() > 0) {
                boolean delivered =
                        mailbox != null
                                && mailbox.deliver(
                                        "extract",
                                        entry.slotKey(),
                                        entry.stackKey(),
                                        item.overflowAmount(),
                                        entry.slotIndex());
                if (!delivered) {
                    anyMailboxFailure = true;
                    continue;
                }
                mailedLootUnits += item.overflowAmount();
                rollbackClears.add(
                        new SlotMutation(
                                entry.slotIndex(),
                                entry.slotKey(),
                                entry.area(),
                                item.fitAmount(),
                                false));
            }
            if (item.fitAmount() > 0) {
                committedTransientMoves.add(
                        new TransientMoveToStorage(
                                entry.slotIndex(),
                                entry.slotKey(),
                                entry.area(),
                                item.fitAmount(),
                                true));
            }
            committedTransientClears.add(
                    new SlotMutation(entry.slotIndex(), entry.slotKey(), entry.area(), 0, true));
        }

        if (anyMailboxFailure) {
            return new ExtractPlan(
                    false,
                    true,
                    mailedLootUnits,
                    mailedLootUnits,
                    0,
                    List.of(),
                    List.of(),
                    List.copyOf(rollbackClears),
                    List.of(),
                    initialSim.snapshot());
        }

        int totalLootUnits = mailedLootUnits;
        List<SlotMutation> nonTransientMutations = new ArrayList<>();
        for (SlotInput loot : nonTransientLoot) {
            totalLootUnits += loot.amount();
            nonTransientMutations.add(
                    new SlotMutation(
                            loot.slotIndex(), loot.slotKey(), loot.area(), loot.amount(), true));
        }
        for (SlotInput foreign : nonTransientForeign) {
            nonTransientMutations.add(
                    new SlotMutation(
                            foreign.slotIndex(), foreign.slotKey(), foreign.area(), 0, true));
        }
        for (SlotInput foreign : transientForeign) {
            committedTransientClears.add(
                    new SlotMutation(
                            foreign.slotIndex(), foreign.slotKey(), foreign.area(), 0, true));
        }
        for (TransientMoveToStorage move : committedTransientMoves) {
            totalLootUnits += move.amountToStore();
        }

        List<QueuedItem> overworldOverflow = new ArrayList<>();
        int mailedOverworldUnits = 0;
        int owIdx = 0;
        for (SlotInput self : transientSelf) {
            int overflow = commitSim.add(self.stackKey(), self.maxStackSize(), self.amount());
            int fit = self.amount() - overflow;
            if (fit > 0) {
                committedTransientMoves.add(
                        new TransientMoveToStorage(
                                self.slotIndex(), self.slotKey(), self.area(), fit, false));
            }
            if (overflow > 0) {
                String owKey = "ow_" + owIdx++;
                boolean delivered =
                        mailbox != null
                                && mailbox.deliver(
                                        "extract",
                                        owKey,
                                        self.stackKey(),
                                        overflow,
                                        self.slotIndex());
                if (delivered) {
                    mailedOverworldUnits += overflow;
                } else {
                    overworldOverflow.add(
                            new QueuedItem(
                                    self.slotIndex(),
                                    owKey,
                                    self.stackKey(),
                                    self.maxStackSize(),
                                    overflow));
                }
            }
            committedTransientClears.add(
                    new SlotMutation(self.slotIndex(), self.slotKey(), self.area(), 0, false));
        }

        return new ExtractPlan(
                true,
                false,
                totalLootUnits,
                mailedLootUnits,
                mailedOverworldUnits,
                List.copyOf(nonTransientMutations),
                List.copyOf(committedTransientMoves),
                List.copyOf(committedTransientClears),
                List.copyOf(overworldOverflow),
                commitSim.snapshot());
    }

    public static TimeoutPlan planTimeout(
            List<SlotInput> inputs, double keepRatio, Random random, MailboxPort mailbox) {
        Objects.requireNonNull(inputs, "inputs");
        Objects.requireNonNull(random, "random");

        List<RaidLootSettlement.LootSlot> lootSlots = new ArrayList<>();
        for (SlotInput input : inputs) {
            if (input != null
                    && input.kind() == ItemKind.CURRENT_RAID_LOOT
                    && input.amount() > 0) {
                lootSlots.add(new RaidLootSettlement.LootSlot(input.slotIndex(), input.amount()));
            }
        }
        RaidLootSettlement.TimeoutSplit split =
                RaidLootSettlement.splitForTimeout(lootSlots, keepRatio, random);
        return planTimeoutWithKeptSplits(inputs, split.keptBySlot(), mailbox);
    }

    /**
     * B-230 L6: timeout plan driven by an already-decided (durably persisted) kept split
     * instead of drawing a new random split. Kept amounts are clamped to each slot's current
     * loot amount; slots absent from the map keep 0. Totals are recomputed from the clamped
     * amounts so {@link TimeoutPlan} unit conservation holds for the supplied inputs.
     */
    public static TimeoutPlan planTimeoutWithKeptSplits(
            List<SlotInput> inputs,
            java.util.Map<Integer, Integer> keptBySlotIndex,
            MailboxPort mailbox) {
        Objects.requireNonNull(inputs, "inputs");
        java.util.Map<Integer, Integer> keptInput =
                keptBySlotIndex == null ? java.util.Map.of() : keptBySlotIndex;
        int totalUnits = 0;
        int keptUnits = 0;
        java.util.Map<Integer, Integer> clampedKept = new java.util.HashMap<>();
        for (SlotInput input : inputs) {
            if (input != null
                    && input.kind() == ItemKind.CURRENT_RAID_LOOT
                    && input.amount() > 0) {
                int kept =
                        Math.max(
                                0,
                                Math.min(
                                        input.amount(),
                                        keptInput.getOrDefault(input.slotIndex(), 0)));
                clampedKept.put(input.slotIndex(), kept);
                totalUnits += input.amount();
                keptUnits += kept;
            }
        }
        RaidLootSettlement.TimeoutSplit split =
                new RaidLootSettlement.TimeoutSplit(
                        totalUnits, keptUnits, totalUnits - keptUnits, java.util.Map.copyOf(clampedKept));

        StorageSim sim = new StorageSim();
        List<SlotMutation> nonTransientMutations = new ArrayList<>();
        List<SlotMutation> transientClears = new ArrayList<>();
        List<SlotInput> keptTransientLoot = new ArrayList<>();
        List<SlotInput> transientSelf = new ArrayList<>();

        for (SlotInput input : inputs) {
            if (input == null || input.amount() <= 0 || input.kind() == ItemKind.EMPTY) {
                continue;
            }
            boolean isTransient =
                    input.area() == SlotArea.CURSOR || input.area() == SlotArea.CRAFTING;
            switch (input.kind()) {
                case FOREIGN_OR_ORPHAN_LOOT -> {
                    if (isTransient) {
                        transientClears.add(
                                new SlotMutation(
                                        input.slotIndex(), input.slotKey(), input.area(), 0, true));
                    } else {
                        nonTransientMutations.add(
                                new SlotMutation(
                                        input.slotIndex(), input.slotKey(), input.area(), 0, true));
                    }
                }
                case CURRENT_RAID_LOOT -> {
                    int kept = split.keptFor(input.slotIndex());
                    if (isTransient) {
                        transientClears.add(
                                new SlotMutation(
                                        input.slotIndex(), input.slotKey(), input.area(), 0, true));
                        if (kept > 0) {
                            keptTransientLoot.add(
                                    new SlotInput(
                                            input.slotIndex(),
                                            input.slotKey(),
                                            input.area(),
                                            input.kind(),
                                            input.stackKey(),
                                            input.maxStackSize(),
                                            kept));
                        }
                    } else {
                        nonTransientMutations.add(
                                new SlotMutation(
                                        input.slotIndex(),
                                        input.slotKey(),
                                        input.area(),
                                        kept,
                                        true));
                        if (input.area() == SlotArea.STORAGE && kept > 0) {
                            sim.setInitialWithAmount(input, kept, ItemKind.SELF_OWNED);
                        }
                    }
                }
                case SELF_OWNED -> {
                    if (input.area() == SlotArea.STORAGE) {
                        sim.setInitial(input);
                    } else if (isTransient) {
                        transientSelf.add(input);
                    }
                }
                case EMPTY -> {}
            }
        }

        List<TransientMoveToStorage> transientToStorage = new ArrayList<>();
        List<QueuedItem> pendingMailboxRetries = new ArrayList<>();
        int mailedLootUnits = 0;

        for (SlotInput loot : keptTransientLoot) {
            int overflow = sim.add(loot.stackKey(), loot.maxStackSize(), loot.amount());
            int fit = loot.amount() - overflow;
            if (fit > 0) {
                transientToStorage.add(
                        new TransientMoveToStorage(
                                loot.slotIndex(), loot.slotKey(), loot.area(), fit, true));
            }
            if (overflow > 0) {
                boolean delivered =
                        mailbox != null
                                && mailbox.deliver(
                                        "timeout",
                                        loot.slotKey(),
                                        loot.stackKey(),
                                        overflow,
                                        loot.slotIndex());
                if (delivered) {
                    mailedLootUnits += overflow;
                } else {
                    pendingMailboxRetries.add(
                            new QueuedItem(
                                    loot.slotIndex(),
                                    loot.slotKey(),
                                    loot.stackKey(),
                                    loot.maxStackSize(),
                                    overflow));
                }
            }
        }

        List<QueuedItem> overworldOverflow = new ArrayList<>();
        int mailedOverworldUnits = 0;
        int owIdx = 0;
        for (SlotInput self : transientSelf) {
            int overflow = sim.add(self.stackKey(), self.maxStackSize(), self.amount());
            int fit = self.amount() - overflow;
            if (fit > 0) {
                transientToStorage.add(
                        new TransientMoveToStorage(
                                self.slotIndex(), self.slotKey(), self.area(), fit, false));
            }
            if (overflow > 0) {
                String owKey = "ow_" + owIdx++;
                boolean delivered =
                        mailbox != null
                                && mailbox.deliver(
                                        "timeout",
                                        owKey,
                                        self.stackKey(),
                                        overflow,
                                        self.slotIndex());
                if (delivered) {
                    mailedOverworldUnits += overflow;
                } else {
                    overworldOverflow.add(
                            new QueuedItem(
                                    self.slotIndex(),
                                    owKey,
                                    self.stackKey(),
                                    self.maxStackSize(),
                                    overflow));
                }
            }
            transientClears.add(
                    new SlotMutation(self.slotIndex(), self.slotKey(), self.area(), 0, false));
        }

        return new TimeoutPlan(
                split.totalUnits(),
                split.keptUnits(),
                split.lostUnits(),
                mailedLootUnits,
                mailedOverworldUnits,
                List.copyOf(nonTransientMutations),
                List.copyOf(transientToStorage),
                List.copyOf(transientClears),
                List.copyOf(pendingMailboxRetries),
                List.copyOf(overworldOverflow),
                sim.snapshot());
    }

    private static final class StorageSim {
        private final ItemKind[] kinds = new ItemKind[STORAGE_SIZE];
        private final String[] keys = new String[STORAGE_SIZE];
        private final int[] maxStacks = new int[STORAGE_SIZE];
        private final int[] amounts = new int[STORAGE_SIZE];

        StorageSim() {
            for (int i = 0; i < STORAGE_SIZE; i++) {
                kinds[i] = ItemKind.EMPTY;
                maxStacks[i] = 64;
            }
        }

        void setInitial(SlotInput input) {
            setInitialWithAmount(input, input.amount(), input.kind());
        }

        void setInitialAsUntagged(SlotInput input) {
            setInitialWithAmount(input, input.amount(), ItemKind.SELF_OWNED);
        }

        void setInitialWithAmount(SlotInput input, int amount, ItemKind kind) {
            int idx = input.slotIndex();
            if (idx < 0 || idx >= STORAGE_SIZE || amount <= 0 || kind == ItemKind.EMPTY) {
                return;
            }
            kinds[idx] = kind;
            keys[idx] = input.stackKey();
            maxStacks[idx] = input.maxStackSize();
            amounts[idx] = amount;
        }

        int add(String stackKey, int maxStackSize, int amount) {
            int remaining = amount;
            for (int i = 0; i < STORAGE_SIZE && remaining > 0; i++) {
                if (kinds[i] == ItemKind.SELF_OWNED
                        && stackKey.equals(keys[i])
                        && amounts[i] < maxStacks[i]) {
                    int take = Math.min(remaining, maxStacks[i] - amounts[i]);
                    amounts[i] += take;
                    remaining -= take;
                }
            }
            for (int i = 0; i < STORAGE_SIZE && remaining > 0; i++) {
                if (kinds[i] == ItemKind.EMPTY) {
                    int take = Math.min(remaining, maxStackSize);
                    kinds[i] = ItemKind.SELF_OWNED;
                    keys[i] = stackKey;
                    maxStacks[i] = maxStackSize;
                    amounts[i] = take;
                    remaining -= take;
                }
            }
            return remaining;
        }

        List<StorageSnapshotSlot> snapshot() {
            List<StorageSnapshotSlot> out = new ArrayList<>(STORAGE_SIZE);
            for (int i = 0; i < STORAGE_SIZE; i++) {
                out.add(
                        new StorageSnapshotSlot(
                                i, kinds[i], keys[i], maxStacks[i], amounts[i]));
            }
            return List.copyOf(out);
        }
    }
}
