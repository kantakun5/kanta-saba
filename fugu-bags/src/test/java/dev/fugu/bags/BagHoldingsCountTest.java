package dev.fugu.bags;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class BagHoldingsCountTest {
    private static final Set<String> TRACKED = Set.of(
            "minecraft:cobblestone",
            "minecraft:diamond",
            "minecraft:shulker_box",
            "minecraft:white_shulker_box");

    @Test
    void sumsTrackedStacksAndIgnoresUntracked() {
        Map<String, Long> counts = BagHoldingsCount.count(
                List.of(
                        BagHoldingsCount.Slot.item("minecraft:cobblestone", 5),
                        BagHoldingsCount.Slot.item("minecraft:dirt", 100),
                        BagHoldingsCount.Slot.item("minecraft:cobblestone", 7),
                        BagHoldingsCount.Slot.item("minecraft:diamond", 0),
                        BagHoldingsCount.Slot.item("minecraft:diamond", 2)),
                TRACKED);

        assertEquals(12L, counts.get("minecraft:cobblestone"));
        assertEquals(2L, counts.get("minecraft:diamond"));
        assertFalse(counts.containsKey("minecraft:dirt"));
        assertEquals(2, counts.size());
    }

    @Test
    void shulkerContentsAreOneLevelAndTheBoxIsNotCounted() {
        BagHoldingsCount.Slot nested = BagHoldingsCount.Slot.shulker(
                "minecraft:white_shulker_box",
                2,
                List.of(BagHoldingsCount.Slot.item("minecraft:diamond", 9)));
        BagHoldingsCount.Slot box = BagHoldingsCount.Slot.shulker(
                "minecraft:shulker_box",
                3,
                List.of(
                        BagHoldingsCount.Slot.item("minecraft:cobblestone", 4),
                        BagHoldingsCount.Slot.item("minecraft:dirt", 8),
                        nested));

        Map<String, Long> counts = BagHoldingsCount.count(List.of(box), TRACKED);

        assertEquals(12L, counts.get("minecraft:cobblestone"));
        assertFalse(counts.containsKey("minecraft:diamond"));
        assertFalse(counts.containsKey("minecraft:dirt"));
        assertFalse(counts.containsKey("minecraft:shulker_box"));
        assertFalse(counts.containsKey("minecraft:white_shulker_box"));
        assertEquals(1, counts.size());
    }

    @Test
    void diffClearsDisappearedBagAndSkipsUnchanged() {
        Map<String, Map<String, Long>> previous = new LinkedHashMap<>();
        previous.put("keep", Map.of("minecraft:cobblestone", 4L));
        previous.put("gone", Map.of("minecraft:diamond", 2L));
        previous.put("edit", Map.of("minecraft:cobblestone", 1L));
        previous.put("emptied", Map.of("minecraft:diamond", 3L));

        Map<String, Map<String, Long>> current = new LinkedHashMap<>();
        current.put("keep", Map.of("minecraft:cobblestone", 4L));
        current.put("edit", Map.of("minecraft:cobblestone", 9L, "minecraft:diamond", 1L));
        current.put("emptied", Map.of());
        current.put("fresh", Map.of("minecraft:cobblestone", 6L));

        Map<String, Map<String, Long>> reported = byId(BagHoldingsCount.diff(previous, current));

        assertFalse(reported.containsKey("keep"));
        assertEquals(Map.of(), reported.get("gone"));
        assertEquals(Map.of(), reported.get("emptied"));
        assertEquals(Map.of("minecraft:cobblestone", 9L, "minecraft:diamond", 1L), reported.get("edit"));
        assertEquals(Map.of("minecraft:cobblestone", 6L), reported.get("fresh"));
        assertEquals(4, reported.size());
        assertTrue(BagHoldingsCount.diff(Map.of(), Map.of("empty-new", Map.of())).isEmpty());
    }

    private static Map<String, Map<String, Long>> byId(List<BagHoldingsCount.Report> reports) {
        Map<String, Map<String, Long>> out = new LinkedHashMap<>();
        for (BagHoldingsCount.Report report : reports) {
            out.put(report.bagId(), report.counts());
        }
        return out;
    }
}
