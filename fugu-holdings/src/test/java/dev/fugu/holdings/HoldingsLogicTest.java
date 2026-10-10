package dev.fugu.holdings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class HoldingsLogicTest {
    private static final Set<String> TRACKED =
            Set.of("minecraft:bone", "minecraft:cobblestone", "minecraft:diamond", "minecraft:shulker_box", "minecraft:blue_shulker_box");

    @Test
    void shulkerCountsOneLevelAndSkipsTheBoxAndUntrackedItems() {
        HoldingsLogic.Stack nested =
                HoldingsLogic.Stack.shulker("minecraft:shulker_box", 1, List.of(HoldingsLogic.Stack.item("minecraft:diamond", 9)));
        HoldingsLogic.Stack outer =
                HoldingsLogic.Stack.shulker(
                        "minecraft:blue_shulker_box",
                        1,
                        List.of(
                                HoldingsLogic.Stack.item("minecraft:bone", 64),
                                HoldingsLogic.Stack.item("minecraft:dirt", 10),
                                nested));
        var counts =
                HoldingsLogic.count(
                        List.of(outer, HoldingsLogic.Stack.item("minecraft:bone", 2), HoldingsLogic.Stack.item("minecraft:dirt", 5)),
                        TRACKED);
        assertEquals(66L, counts.get("minecraft:bone"));
        assertFalse(counts.containsKey("minecraft:diamond"));
        assertFalse(counts.containsKey("minecraft:shulker_box"));
        assertFalse(counts.containsKey("minecraft:blue_shulker_box"));
        assertFalse(counts.containsKey("minecraft:dirt"));
    }

    @Test
    void emptyShulkerAndUntrackedOnlyClearTheHolder() {
        assertEquals(
                java.util.Map.of(),
                HoldingsLogic.count(
                        List.of(HoldingsLogic.Stack.shulker("minecraft:shulker_box", 1, List.of())),
                        Set.of("minecraft:shulker_box")));
        assertEquals(
                java.util.Map.of(),
                HoldingsLogic.count(List.of(HoldingsLogic.Stack.item("minecraft:dirt", 64)), Set.of("minecraft:bone")));
        assertEquals(java.util.Map.of(), HoldingsLogic.count(List.of(HoldingsLogic.Stack.item("minecraft:bone", 1)), Set.of()));
    }

    @Test
    void playerSourcesAreCountedOnceIncludingShulkerContents() {
        HoldingsLogic.Stack bone = HoldingsLogic.Stack.item("minecraft:bone", 1);
        List<HoldingsLogic.Stack> piles =
                HoldingsLogic.playerPiles(
                        List.of(HoldingsLogic.Stack.shulker("minecraft:shulker_box", 1, List.of(HoldingsLogic.Stack.item("minecraft:bone", 30)))),
                        List.of(bone),
                        List.of(bone),
                        bone,
                        List.of(bone));
        assertEquals(java.util.Map.of("minecraft:bone", 34L), HoldingsLogic.count(piles, TRACKED));
    }

    @Test
    void doubleChestHalvesUseBlockInventoryOnceEach() {
        List<HoldingsLogic.Stack> half = List.of(HoldingsLogic.Stack.item("minecraft:cobblestone", 64));
        List<HoldingsLogic.Stack> combined =
                List.of(HoldingsLogic.Stack.item("minecraft:cobblestone", 64), HoldingsLogic.Stack.item("minecraft:cobblestone", 64));
        HoldingsLogic.ChestHalf left = new HoldingsLogic.ChestHalf(half, combined);
        HoldingsLogic.ChestHalf right = new HoldingsLogic.ChestHalf(half, combined);
        assertEquals(64L, HoldingsLogic.count(HoldingsLogic.chestBlockPiles(left), TRACKED).get("minecraft:cobblestone"));
        assertEquals(128L, HoldingsLogic.count(left.combinedInventory(), TRACKED).get("minecraft:cobblestone"));
        assertEquals(
                128L,
                HoldingsLogic.countChunk(List.of(left, right), List.of(), TRACKED).get("minecraft:cobblestone"));
        assertEquals(
                256L,
                HoldingsLogic.count(List.of(combined, combined).stream().flatMap(List::stream).toList(), TRACKED)
                        .get("minecraft:cobblestone"));
    }

    @Test
    void chunkKeyUsesWorldAndChunkCoordinates() {
        assertEquals("world:-3:12", HoldingsLogic.chunkKey("world", -3, 12));
        assertEquals("world_the_end:0:0", HoldingsLogic.chunkKey("world_the_end", 0, 0));
    }

    @Test
    void chunkQueueDrainsTwentyPerTick() {
        ArrayDeque<Integer> queue = new ArrayDeque<>();
        for (int i = 0; i < 45; i++) {
            queue.addLast(i);
        }
        assertEquals(20, HoldingsLogic.CHUNKS_PER_TICK);
        List<Integer> first = HoldingsLogic.pollBatch(queue, HoldingsLogic.CHUNKS_PER_TICK);
        List<Integer> second = HoldingsLogic.pollBatch(queue, HoldingsLogic.CHUNKS_PER_TICK);
        List<Integer> third = HoldingsLogic.pollBatch(queue, HoldingsLogic.CHUNKS_PER_TICK);
        assertEquals(20, first.size());
        assertEquals(0, first.get(0));
        assertEquals(19, first.get(19));
        assertEquals(20, second.get(0));
        assertEquals(List.of(40, 41, 42, 43, 44), third);
        assertEquals(List.of(), HoldingsLogic.pollBatch(queue, HoldingsLogic.CHUNKS_PER_TICK));
        queue.addLast(7);
        assertEquals(List.of(), HoldingsLogic.pollBatch(queue, 0));
        assertEquals(1, queue.size());
    }

    @Test
    void statusAndScanMessagesAreShortJapanese() {
        ZoneId tokyo = ZoneId.of("Asia/Tokyo");
        long at = Instant.parse("2026-10-10T11:15:03Z").toEpochMilli();
        assertEquals("走査はまだありません。待ち 0", HoldingsTexts.status(0L, 0, tokyo));
        assertEquals("最終走査 10-10 20:15、待ち 12", HoldingsTexts.status(at, 12, tokyo));
        assertEquals("数えました。プレイヤー 2、チャンク 15", HoldingsTexts.scanDone(2, 15));
    }

    @Test
    void emptyChunksWithoutContainersAreNotWritten() {
        Set<String> reported = new HashSet<>();
        assertFalse(HoldingsLogic.trackChunkReport(reported, "world:0:0", true, false));
        assertTrue(HoldingsLogic.trackChunkReport(reported, "world:0:0", false, true));
        assertTrue(reported.contains("world:0:0"));
        assertTrue(HoldingsLogic.trackChunkReport(reported, "world:0:0", true, false));
        assertFalse(reported.contains("world:0:0"));
        assertFalse(HoldingsLogic.trackChunkReport(reported, "world:0:0", true, false));
        assertTrue(HoldingsLogic.trackChunkReport(reported, "world:1:0", true, true));
    }
}
