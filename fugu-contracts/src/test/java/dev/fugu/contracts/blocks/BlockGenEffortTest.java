package dev.fugu.contracts.blocks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class BlockGenEffortTest {

    @Test
    void allProfilesHaveExactValues() {
        assertEquals(4, BlockGenEffort.values().length);

        assertEquals("low", BlockGenEffort.LOW.wireName());
        assertEquals(60_000L, BlockGenEffort.LOW.aiBudgetMs());
        assertEquals(70_000L, BlockGenEffort.LOW.inferenceTimeoutMs());
        assertEquals(90_000L, BlockGenEffort.LOW.totalDeadlineMs());
        assertEquals(100_000L, BlockGenEffort.LOW.requestDeadlineMs());
        assertEquals("gemini-helium-low", BlockGenEffort.LOW.modelId());

        assertEquals("medium", BlockGenEffort.MEDIUM.wireName());
        assertEquals(120_000L, BlockGenEffort.MEDIUM.aiBudgetMs());
        assertEquals(130_000L, BlockGenEffort.MEDIUM.inferenceTimeoutMs());
        assertEquals(150_000L, BlockGenEffort.MEDIUM.totalDeadlineMs());
        assertEquals(160_000L, BlockGenEffort.MEDIUM.requestDeadlineMs());
        assertEquals("gemini-helium-medium", BlockGenEffort.MEDIUM.modelId());

        assertEquals("high", BlockGenEffort.HIGH.wireName());
        assertEquals(240_000L, BlockGenEffort.HIGH.aiBudgetMs());
        assertEquals(250_000L, BlockGenEffort.HIGH.inferenceTimeoutMs());
        assertEquals(270_000L, BlockGenEffort.HIGH.totalDeadlineMs());
        assertEquals(280_000L, BlockGenEffort.HIGH.requestDeadlineMs());
        assertEquals("gemini-helium-high", BlockGenEffort.HIGH.modelId());

        assertEquals("xhigh", BlockGenEffort.XHIGH.wireName());
        assertEquals(300_000L, BlockGenEffort.XHIGH.aiBudgetMs());
        assertEquals(310_000L, BlockGenEffort.XHIGH.inferenceTimeoutMs());
        assertEquals(330_000L, BlockGenEffort.XHIGH.totalDeadlineMs());
        assertEquals(340_000L, BlockGenEffort.XHIGH.requestDeadlineMs());
        assertEquals("gemini-helium-xhigh", BlockGenEffort.XHIGH.modelId());

        for (BlockGenEffort effort : BlockGenEffort.values()) {
            assertEquals("gemini-helium-" + effort.wireName(), effort.modelId());
            assertEquals(effort, BlockGenEffort.fromWireName(effort.wireName()));
            assertEquals(effort, BlockGenEffort.inferFromModel(effort.modelId()));
            assertTrue(effort.aiBudgetMs() < effort.inferenceTimeoutMs(), effort.name());
            assertTrue(effort.inferenceTimeoutMs() < effort.totalDeadlineMs(), effort.name());
            assertTrue(effort.totalDeadlineMs() < effort.requestDeadlineMs(), effort.name());
        }
    }

    @Test
    void inferFromModelExactOnly() {
        assertEquals(BlockGenEffort.LOW, BlockGenEffort.inferFromModel("gemini-helium-low"));
        assertEquals(BlockGenEffort.MEDIUM, BlockGenEffort.inferFromModel("gemini-helium-medium"));
        assertEquals(BlockGenEffort.HIGH, BlockGenEffort.inferFromModel("gemini-helium-high"));
        assertEquals(BlockGenEffort.XHIGH, BlockGenEffort.inferFromModel("gemini-helium-xhigh"));

        // Non-helium / custom models are not inferred.
        assertNull(BlockGenEffort.inferFromModel("gemini-4-neon"));
        assertNull(BlockGenEffort.inferFromModel("custom-model"));
        assertNull(BlockGenEffort.inferFromModel("gpt-example"));
        // Null and partial / extended / case-mismatched names are not inferred.
        assertNull(BlockGenEffort.inferFromModel(null));
        assertNull(BlockGenEffort.inferFromModel(""));
        assertNull(BlockGenEffort.inferFromModel("gemini-helium-"));
        assertNull(BlockGenEffort.inferFromModel("gemini-helium-low-extra"));
        assertNull(BlockGenEffort.inferFromModel("xgemini-helium-low"));
        assertNull(BlockGenEffort.inferFromModel("gemini-helium-LOW"));
        assertNull(BlockGenEffort.inferFromModel("gemini-helium-medium "));
        assertNull(BlockGenEffort.inferFromModel("gemini-helium-ultra"));
    }

    @Test
    void fromWireNameRejectsUppercaseUnknownAndNullWithoutEchoingInput() {
        assertEquals(BlockGenEffort.LOW, BlockGenEffort.fromWireName("low"));
        assertEquals(BlockGenEffort.MEDIUM, BlockGenEffort.fromWireName("medium"));
        assertEquals(BlockGenEffort.HIGH, BlockGenEffort.fromWireName("high"));
        assertEquals(BlockGenEffort.XHIGH, BlockGenEffort.fromWireName("xhigh"));

        for (String bad : new String[] {
                null, "", "LOW", "Low", "MEDIUM", "HIGH", "XHIGH", "Xhigh",
                "ultra", " low", "low ", "gemini-helium-low"}) {
            IllegalArgumentException error = assertThrows(
                    IllegalArgumentException.class,
                    () -> BlockGenEffort.fromWireName(bad),
                    String.valueOf(bad));
            if (bad != null && !bad.isEmpty()) {
                assertFalse(error.getMessage().contains(bad),
                        "message must not echo input: " + error.getMessage());
            }
        }

        String secretLike = "super-secret-effort-input-12345";
        IllegalArgumentException error = assertThrows(
                IllegalArgumentException.class,
                () -> BlockGenEffort.fromWireName(secretLike));
        assertFalse(error.getMessage().contains(secretLike));
    }

    @Test
    void workerTimeoutEnvelopeConstantsAreXhighUpperBounds() {
        assertEquals(310_000L, CustomBlockContract.WORKER_INFERENCE_TIMEOUT_MS);
        assertEquals(330_000L, CustomBlockContract.WORKER_TOTAL_DEADLINE_MS);
        assertEquals(360_000L, CustomBlockContract.WORKER_CLIENT_HTTP_TIMEOUT_MS);
        assertEquals(BlockGenEffort.XHIGH.inferenceTimeoutMs(),
                CustomBlockContract.WORKER_INFERENCE_TIMEOUT_MS);
        assertEquals(BlockGenEffort.XHIGH.totalDeadlineMs(),
                CustomBlockContract.WORKER_TOTAL_DEADLINE_MS);
        assertEquals(BlockGenEffort.XHIGH.requestDeadlineMs() + 20_000L,
                CustomBlockContract.WORKER_CLIENT_HTTP_TIMEOUT_MS);
    }
}
