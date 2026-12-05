package dev.fugu.proposal.bridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class JevCadenceTest {
    @Test
    void pauseAndGap() {
        assertTrue(JevCadence.paused(100, 101));
        assertFalse(JevCadence.paused(101, 101));
        assertFalse(JevCadence.paused(200, 0));
        assertTrue(JevCadence.gapOpen(1_000, 0, JevCadence.MIN_GAP_MILLIS));
        assertFalse(JevCadence.gapOpen(1_000, 500, JevCadence.MIN_GAP_MILLIS));
        assertTrue(JevCadence.gapOpen(500 + JevCadence.MIN_GAP_MILLIS, 500, JevCadence.MIN_GAP_MILLIS));
    }

    @Test
    void retainKeepsNamedCatalogRows() {
        String json =
                "{\"catalog\":[{\"id\":\"minecraft:diamond\",\"p\":375.0,\"v\":0},"
                        + "{\"id\":\"minecraft:dirt\",\"p\":0.2,\"v\":0}],\"itemFlows\":["
                        + "{\"id\":\"minecraft:dirt\",\"trades\":1}]}";
        String kept = CatalogSlice.retain(json, Set.of("minecraft:diamond"));
        assertTrue(kept.contains("minecraft:diamond"));
        assertFalse(kept.contains("minecraft:dirt\",\"p\""));
        assertTrue(kept.contains("\"itemFlows\""));
        assertTrue(kept.contains("minecraft:dirt\",\"trades\""));
        assertEquals(json, CatalogSlice.retain(json, Set.of()));
    }

    @Test
    void sliceForEvalPrioritizesTradedItemsWithinMaxTargets() {
        StringBuilder cat = new StringBuilder();
        for (int i = 0; i < 150; i++) {
            if (i > 0) {
                cat.append(',');
            }
            cat.append("{\"id\":\"minecraft:item_").append(i).append("\",\"p\":10.0,\"v\":0}");
        }
        String json =
                "{\"note\":\"{\\\"catalog\\\":[{\\\"id\\\":\\\"fake\\\"}]}\",\"catalog\":["
                        + cat
                        + "],\"itemFlows\":["
                        + "{\"id\":\"minecraft:item_140\",\"trades\":5},"
                        + "{\"id\":\"minecraft:item_145\",\"trades\":12},"
                        + "{\"id\":\"minecraft:item_130\",\"trades\":0}"
                        + "]}";

        CatalogSlice.SliceResult slice = CatalogSlice.sliceForEval(json, null, 5);
        assertEquals(
                List.of(
                        "minecraft:item_145",
                        "minecraft:item_140",
                        "minecraft:item_0",
                        "minecraft:item_1",
                        "minecraft:item_2"),
                slice.evaluatedIds());
        assertTrue(slice.json().contains("\"id\":\"minecraft:item_145\""));
        assertTrue(slice.json().contains("\"id\":\"minecraft:item_140\""));
        assertFalse(slice.json().contains("\"id\":\"minecraft:item_130\",\"p\""));
        assertEquals(150, CatalogSlice.sliceForEval(json, null, 0).evaluatedIds().size());
    }

    @Test
    void retainIgnoresBracketsAndQuotesInsideStringLiterals() {
        String json =
                "{\"note\":\"[{\\\"id\\\":\\\"fake\\\"}]\",\"catalog\":["
                        + "{\"id\":\"minecraft:diamond\",\"label\":\"}]}\\\"\",\"p\":100.0,\"v\":1},"
                        + "{\"id\":\"minecraft:dirt\",\"p\":0.2,\"v\":0}]}";
        String kept = CatalogSlice.retain(json, Set.of("minecraft:diamond"));
        assertTrue(kept.contains("minecraft:diamond"));
        assertFalse(kept.contains("minecraft:dirt"));
    }
}
