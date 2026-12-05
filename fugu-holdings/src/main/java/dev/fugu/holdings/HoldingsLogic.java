package dev.fugu.holdings;

import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class HoldingsLogic {
    public static final int CHUNKS_PER_TICK = 20;
    public static final int MAX_CONTAINER_DEPTH = 16;

    private HoldingsLogic() {}

    public record Stack(String id, long amount, List<Stack> shulkerContents) {
        public static Stack item(String id, long amount) {
            return new Stack(id, amount, null);
        }

        public static Stack container(String id, long amount, List<Stack> contents) {
            return new Stack(id, amount, contents == null ? List.of() : List.copyOf(contents));
        }

        public static Stack shulker(String id, long amount, List<Stack> contents) {
            return container(id, amount, contents);
        }

        public boolean shulker() {
            return shulkerContents != null;
        }
    }

    public record ChestHalf(List<Stack> blockInventory, List<Stack> combinedInventory) {}

    public static String chunkKey(String worldName, int chunkX, int chunkZ) {
        return worldName + ":" + chunkX + ":" + chunkZ;
    }

    public static List<Stack> chestBlockPiles(ChestHalf half) {
        if (half == null || half.blockInventory() == null) {
            return List.of();
        }
        return half.blockInventory();
    }

    public static List<Stack> playerPiles(
            List<Stack> storage, List<Stack> armor, List<Stack> offhand, Stack cursor, List<Stack> ender) {
        int count = size(storage) + size(armor) + size(offhand) + (cursor == null ? 0 : 1) + size(ender);
        if (count == 0) {
            return List.of();
        }
        ArrayList<Stack> all = new ArrayList<>(count);
        append(all, storage);
        append(all, armor);
        append(all, offhand);
        if (cursor != null && cursor.amount() > 0) {
            all.add(cursor);
        }
        append(all, ender);
        return all.isEmpty() ? List.of() : all;
    }

    public static Map<String, Long> countChunk(List<ChestHalf> chests, List<Stack> otherBlocks, Set<String> tracked) {
        ArrayList<Stack> all = new ArrayList<>();
        if (chests != null) {
            for (int i = 0; i < chests.size(); i++) {
                all.addAll(chestBlockPiles(chests.get(i)));
            }
        }
        append(all, otherBlocks);
        return count(all, tracked);
    }

    public static Map<String, Long> count(List<Stack> stacks, Set<String> tracked) {
        if (tracked == null || tracked.isEmpty() || stacks == null || stacks.isEmpty()) {
            return Map.of();
        }
        Map<String, Long> totals = new HashMap<>();
        for (int i = 0; i < stacks.size(); i++) {
            add(totals, stacks.get(i), tracked, 1L, 0);
        }
        return totals.isEmpty() ? Map.of() : Map.copyOf(totals);
    }

    /**
     * Whether a chunk count must be written. Chunks with neither tracked items, containers, nor an
     * earlier non-empty report this session are skipped so that travel does not flood the writer.
     * Updates {@code reported}.
     */
    public static boolean trackChunkReport(
            Set<String> reported, String key, boolean empty, boolean hasContainer) {
        if (!empty) {
            reported.add(key);
            return true;
        }
        boolean known = reported.remove(key);
        return known || hasContainer;
    }

    public static <T> List<T> pollBatch(Deque<T> queue, int limit) {
        if (queue == null || queue.isEmpty() || limit <= 0) {
            return List.of();
        }
        int n = Math.min(limit, queue.size());
        ArrayList<T> batch = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            batch.add(queue.removeFirst());
        }
        return batch;
    }

    private static void add(
            Map<String, Long> totals, Stack stack, Set<String> tracked, long multiplier, int depth) {
        if (stack == null || stack.amount() <= 0L || multiplier <= 0L) {
            return;
        }
        long copies = saturatingMul(stack.amount(), multiplier);
        if (copies <= 0L) {
            return;
        }
        String id = stack.id();
        if (id != null && !id.isBlank() && tracked.contains(id)) {
            totals.merge(id, copies, HoldingsLogic::saturatingAdd);
        }
        if (stack.shulker() && depth < MAX_CONTAINER_DEPTH) {
            List<Stack> contents = stack.shulkerContents();
            for (int i = 0; i < contents.size(); i++) {
                add(totals, contents.get(i), tracked, copies, depth + 1);
            }
        }
    }

    private static long saturatingAdd(long a, long b) {
        try {
            return Math.addExact(a, b);
        } catch (ArithmeticException ex) {
            return Long.MAX_VALUE;
        }
    }

    private static long saturatingMul(long a, long b) {
        try {
            return Math.multiplyExact(a, b);
        } catch (ArithmeticException ex) {
            return Long.MAX_VALUE;
        }
    }

    private static int size(List<?> items) {
        return items == null ? 0 : items.size();
    }

    private static void append(List<Stack> dest, List<Stack> src) {
        if (src == null) {
            return;
        }
        for (int i = 0; i < src.size(); i++) {
            Stack stack = src.get(i);
            if (stack != null) {
                dest.add(stack);
            }
        }
    }
}
