package dev.fugu.proposal.bridge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
}
