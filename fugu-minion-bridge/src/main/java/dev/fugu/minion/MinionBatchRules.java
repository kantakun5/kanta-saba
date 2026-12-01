package dev.fugu.minion;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.ToIntFunction;
import org.bukkit.Location;
import org.bukkit.block.Container;
import org.bukkit.block.DoubleChest;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;

/** Pure WAL recovery evaluation (BUG-047) and chest ownership/canonicalization rules (BUG-048). */
final class MinionBatchRules {
    private MinionBatchRules() {}

    enum PreparingOutcome {
        ALL_REMOVED,
        NONE_REMOVED,
        DEFER,
        AMBIGUOUS
    }

    record MinionChestRef(UUID owner, String chestKey) {}

    static PreparingOutcome evaluatePreparing(
            List<SellJournal.SlotTake> takes,
            ToIntFunction<SellJournal.SlotTake> currentCountLookup) {
        if (takes == null || takes.isEmpty()) {
            return PreparingOutcome.AMBIGUOUS;
        }
        boolean allRemoved = true;
        boolean noneRemoved = true;
        for (SellJournal.SlotTake take : takes) {
            int current = currentCountLookup.applyAsInt(take);
            if (current == -1) {
                return PreparingOutcome.DEFER;
            }
            if (current < -1) {
                return PreparingOutcome.AMBIGUOUS;
            }
            if (current > take.beforeCount() - take.takeCount()) {
                allRemoved = false;
            }
            if (current < take.beforeCount()) {
                noneRemoved = false;
            }
        }
        if (allRemoved && !noneRemoved) {
            return PreparingOutcome.ALL_REMOVED;
        }
        if (noneRemoved) {
            return PreparingOutcome.NONE_REMOVED;
        }
        return PreparingOutcome.AMBIGUOUS;
    }

    static Set<String> findSharedChests(List<MinionChestRef> refs) {
        Map<String, Set<UUID>> ownersByChest = new HashMap<>();
        for (MinionChestRef ref : refs) {
            if (ref == null || ref.owner() == null || ref.chestKey() == null) {
                continue;
            }
            ownersByChest.computeIfAbsent(ref.chestKey(), k -> new HashSet<>()).add(ref.owner());
        }
        Set<String> shared = new HashSet<>();
        for (Map.Entry<String, Set<UUID>> entry : ownersByChest.entrySet()) {
            if (entry.getValue().size() > 1) {
                shared.add(entry.getKey());
            }
        }
        return shared;
    }

    static String canonicalChestKey(Location chest, Inventory inventory) {
        if (inventory != null && inventory.getHolder() instanceof DoubleChest dc) {
            Location left = containerLocation(dc.getLeftSide());
            Location right = containerLocation(dc.getRightSide());
            if (left != null && right != null && left.getWorld() != null) {
                String a = coordKey(left);
                String b = coordKey(right);
                return a.compareTo(b) <= 0 ? (a + "#" + b) : (b + "#" + a);
            }
        }
        return coordKey(chest);
    }

    private static Location containerLocation(InventoryHolder holder) {
        if (holder instanceof Container container && container.getBlock() != null) {
            return container.getBlock().getLocation();
        }
        return null;
    }

    private static String coordKey(Location loc) {
        return loc.getWorld().getUID()
                + "|"
                + loc.getBlockX()
                + "|"
                + loc.getBlockY()
                + "|"
                + loc.getBlockZ();
    }
}
