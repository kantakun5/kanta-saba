package dev.fugu.raid;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import org.bukkit.inventory.ItemStack;

/**
 * Pure-Java timeout loot settlement math: unit-level floor(total * ratio) uniform random
 * selection without replacement and stack consolidation.
 */
public final class RaidLootSettlement {
    private RaidLootSettlement() {}

    public record LootSlot(int slotIndex, int amount) {
        public LootSlot {
            if (amount < 0) {
                throw new IllegalArgumentException("amount must be >= 0: " + amount);
            }
        }
    }

    public record ItemSnapshot(String stackKey, int maxStackSize, int amount) {
        public ItemSnapshot {
            if (stackKey == null || stackKey.isBlank()) {
                throw new IllegalArgumentException("stackKey must not be blank");
            }
            if (maxStackSize < 1) {
                throw new IllegalArgumentException("maxStackSize must be >= 1");
            }
            if (amount < 0) {
                throw new IllegalArgumentException("amount must be >= 0");
            }
        }
    }

    public record TimeoutSplit(
            int totalUnits,
            int keptUnits,
            int lostUnits,
            Map<Integer, Integer> keptBySlot) {
        public TimeoutSplit {
            keptBySlot = keptBySlot == null ? Map.of() : Map.copyOf(keptBySlot);
        }

        public int keptFor(int slotIndex) {
            return keptBySlot.getOrDefault(slotIndex, 0);
        }
    }

    public record SnapshotSplit(
            int totalUnits,
            int keptUnits,
            int lostUnits,
            List<ItemSnapshot> keptSnapshots) {
        public SnapshotSplit {
            keptSnapshots = keptSnapshots == null ? List.of() : List.copyOf(keptSnapshots);
        }
    }

    /**
     * Splits loot slots at unit granularity so that {@code floor(totalUnits * keepRatio)} units
     * are uniformly selected without replacement and {@code keptUnits + lostUnits == totalUnits}.
     */
    public static TimeoutSplit splitForTimeout(
            List<LootSlot> slots, double keepRatio, Random random) {
        Objects.requireNonNull(slots, "slots");
        Objects.requireNonNull(random, "random");
        if (Double.isNaN(keepRatio)
                || Double.isInfinite(keepRatio)
                || keepRatio < 0.0
                || keepRatio > 1.0) {
            throw new IllegalArgumentException("keepRatio must be in [0.0, 1.0]: " + keepRatio);
        }

        long totalLong = 0L;
        for (LootSlot slot : slots) {
            if (slot != null && slot.amount() > 0) {
                totalLong += slot.amount();
            }
        }
        if (totalLong > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("totalUnits exceeds Integer.MAX_VALUE: " + totalLong);
        }
        int totalUnits = (int) totalLong;
        long keepLong = (long) Math.floor((double) totalLong * keepRatio);
        keepLong = Math.max(0L, Math.min(totalLong, keepLong));
        int keepUnits = (int) keepLong;
        int lostUnits = totalUnits - keepUnits;

        if (totalUnits == 0 || keepUnits == 0) {
            return new TimeoutSplit(totalUnits, 0, totalUnits, Map.of());
        }

        if (keepUnits == totalUnits) {
            Map<Integer, Integer> keptAll = new LinkedHashMap<>();
            for (LootSlot slot : slots) {
                if (slot != null && slot.amount() > 0) {
                    keptAll.merge(slot.slotIndex(), slot.amount(), Integer::sum);
                }
            }
            return new TimeoutSplit(totalUnits, keepUnits, 0, keptAll);
        }

        int[] pool = new int[totalUnits];
        int cursor = 0;
        for (LootSlot slot : slots) {
            if (slot == null || slot.amount() <= 0) {
                continue;
            }
            for (int i = 0; i < slot.amount(); i++) {
                pool[cursor++] = slot.slotIndex();
            }
        }

        for (int i = 0; i < keepUnits; i++) {
            int j = i + random.nextInt(totalUnits - i);
            int tmp = pool[i];
            pool[i] = pool[j];
            pool[j] = tmp;
        }

        Map<Integer, Integer> keptBySlot = new LinkedHashMap<>();
        for (int i = 0; i < keepUnits; i++) {
            keptBySlot.merge(pool[i], 1, Integer::sum);
        }
        return new TimeoutSplit(totalUnits, keepUnits, lostUnits, keptBySlot);
    }

    /** Consolidates matching snapshots up to each item's {@code maxStackSize}. */
    public static List<ItemSnapshot> consolidate(List<ItemSnapshot> snapshots) {
        Objects.requireNonNull(snapshots, "snapshots");
        Map<String, Integer> totals = new LinkedHashMap<>();
        Map<String, Integer> maxStacks = new LinkedHashMap<>();
        for (ItemSnapshot snapshot : snapshots) {
            if (snapshot == null || snapshot.amount() <= 0) {
                continue;
            }
            totals.merge(snapshot.stackKey(), snapshot.amount(), Math::addExact);
            maxStacks.putIfAbsent(snapshot.stackKey(), snapshot.maxStackSize());
        }
        List<ItemSnapshot> merged = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : totals.entrySet()) {
            String key = entry.getKey();
            int remaining = entry.getValue();
            int maxStack = maxStacks.get(key);
            while (remaining > 0) {
                int stackAmount = Math.min(maxStack, remaining);
                merged.add(new ItemSnapshot(key, maxStack, stackAmount));
                remaining -= stackAmount;
            }
        }
        return List.copyOf(merged);
    }

    public static SnapshotSplit splitSnapshots(
            List<ItemSnapshot> snapshots, double keepRatio, Random random) {
        Objects.requireNonNull(snapshots, "snapshots");
        List<LootSlot> slots = new ArrayList<>(snapshots.size());
        for (int i = 0; i < snapshots.size(); i++) {
            ItemSnapshot snapshot = snapshots.get(i);
            if (snapshot != null && snapshot.amount() > 0) {
                slots.add(new LootSlot(i, snapshot.amount()));
            }
        }
        TimeoutSplit split = splitForTimeout(slots, keepRatio, random);
        List<ItemSnapshot> keptRaw = new ArrayList<>();
        for (Map.Entry<Integer, Integer> entry : split.keptBySlot().entrySet()) {
            int kept = entry.getValue();
            if (kept > 0) {
                ItemSnapshot source = snapshots.get(entry.getKey());
                keptRaw.add(new ItemSnapshot(source.stackKey(), source.maxStackSize(), kept));
            }
        }
        return new SnapshotSplit(
                split.totalUnits(), split.keptUnits(), split.lostUnits(), consolidate(keptRaw));
    }

    /**
     * Clears raid loot tags from an extracted or timeout-kept stack via
     * {@link RaidLootTag#clearToVanilla(ItemStack)}, normalizing clean P5 treasure to pure vanilla
     * while preserving custom metadata on player-owned gear (P0-01).
     */
    public static boolean clearSettledLoot(ItemStack stack) {
        return RaidLootTag.clearToVanilla(stack);
    }

    /**
     * Clones {@code original} with the settled {@code amount} and applies
     * {@link RaidLootTag#clearToVanilla(ItemStack)} when {@code clearLootTag} is {@code true}.
     */
    public static ItemStack prepareSettledStack(
            ItemStack original, int amount, boolean clearLootTag) {
        if (original == null || original.getType().isAir() || amount <= 0) {
            return null;
        }
        ItemStack copy = original.clone();
        copy.setAmount(amount);
        if (clearLootTag) {
            RaidLootTag.clearToVanilla(copy);
        }
        return copy;
    }
}
