package dev.fugu.blockgen.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.contracts.blocks.BlockGenEffort;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** B-267: WorkerConfig effort resolution (CLI flags, inference, backwards compatibility). */
class WorkerConfigTest {
    private static final String SECRET = "test-secret-123456789";

    @TempDir Path tempDir;

    private WorkerConfig parseWith(String... extra) {
        List<String> args = new ArrayList<>(List.of(
                "--secret", SECRET,
                "--work-dir", tempDir.resolve("w-" + Integer.toHexString(List.of(extra).hashCode())).toString()));
        args.addAll(List.of(extra));
        return WorkerConfig.parse(args.toArray(new String[0]));
    }

    @Test
    void defaultsAreHeliumMedium() {
        WorkerConfig c = parseWith();
        assertEquals("gemini-helium-medium", c.aiModel());
        assertEquals(BlockGenEffort.MEDIUM, c.aiEffort());
        assertEquals(BlockGenEffort.MEDIUM, WorkerConfig.DEFAULT_AI_EFFORT);
        assertTrue(c.toString().contains("aiEffort=MEDIUM"), c.toString());
        assertFalse(c.toString().contains(SECRET), "toString must never print the secret");
    }

    @Test
    void effortOnlySelectsHeliumModel() {
        WorkerConfig high = parseWith("--ai-effort", "high");
        assertEquals("gemini-helium-high", high.aiModel());
        assertEquals(BlockGenEffort.HIGH, high.aiEffort());

        WorkerConfig xhigh = parseWith("--ai-effort", "xhigh");
        assertEquals("gemini-helium-xhigh", xhigh.aiModel());
        assertEquals(BlockGenEffort.XHIGH, xhigh.aiEffort());

        // CLI values are lowercased before parsing.
        WorkerConfig upper = parseWith("--ai-effort", "HIGH");
        assertEquals("gemini-helium-high", upper.aiModel());
        assertEquals(BlockGenEffort.HIGH, upper.aiEffort());
    }

    @Test
    void modelOnlyInfersHeliumEffortOrFallsBackToMedium() {
        WorkerConfig low = parseWith("--ai-model", "gemini-helium-low");
        assertEquals("gemini-helium-low", low.aiModel());
        assertEquals(BlockGenEffort.LOW, low.aiEffort());

        WorkerConfig custom = parseWith("--ai-model", "custom-model-x");
        assertEquals("custom-model-x", custom.aiModel());
        assertEquals(BlockGenEffort.MEDIUM, custom.aiEffort());
    }

    @Test
    void bothModelAndEffortMatchingHeliumAccepted() {
        WorkerConfig c = parseWith("--ai-model", "gemini-helium-high", "--ai-effort", "high");
        assertEquals("gemini-helium-high", c.aiModel());
        assertEquals(BlockGenEffort.HIGH, c.aiEffort());
    }

    @Test
    void bothModelAndEffortMismatchingHeliumRejectedWithoutEcho() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> parseWith("--ai-model", "gemini-helium-low", "--ai-effort", "high"));
        assertEquals("ai model and ai effort mismatch", ex.getMessage());
        assertFalse(ex.getMessage().contains("gemini-helium-low"));
        assertFalse(ex.getMessage().contains("high"));
    }

    @Test
    void customModelWithExplicitEffortAllowed() {
        WorkerConfig c = parseWith("--ai-model", "custom-model-x", "--ai-effort", "xhigh");
        assertEquals("custom-model-x", c.aiModel());
        assertEquals(BlockGenEffort.XHIGH, c.aiEffort());
    }

    @Test
    void unknownEffortRejectedWithoutEchoingInput() {
        String marker = "ultra-secret-marker";
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> parseWith("--ai-effort", marker));
        assertEquals("unknown ai effort", ex.getMessage());
        assertFalse(ex.getMessage().contains(marker));
        assertThrows(IllegalArgumentException.class, () -> parseWith("--ai-effort", "ULTRA"));
        assertThrows(IllegalArgumentException.class, () -> parseWith("--ai-effort", ""));
    }

    @Test
    void directConstructionNormalizesNullEffortFromModel() {
        URI url = URI.create("http://127.0.0.1:28895/v1");
        WorkerConfig helium = new WorkerConfig("127.0.0.1", 0, SECRET, url, "gemini-helium-high",
                tempDir.resolve("w-direct1"), false, false, null);
        assertEquals(BlockGenEffort.HIGH, helium.aiEffort());

        WorkerConfig custom = new WorkerConfig("127.0.0.1", 0, SECRET, url, "custom-model-x",
                tempDir.resolve("w-direct2"), false, false, null);
        assertEquals(BlockGenEffort.MEDIUM, custom.aiEffort());

        WorkerConfig explicit = new WorkerConfig("127.0.0.1", 0, SECRET, url, "custom-model-x",
                tempDir.resolve("w-direct3"), false, false, BlockGenEffort.XHIGH);
        assertEquals(BlockGenEffort.XHIGH, explicit.aiEffort());

        // Backwards-compatible overloads: 8-arg canonical, 7-arg create, 6-arg convenience.
        WorkerConfig old8 = new WorkerConfig("127.0.0.1", 0, SECRET, url, "gemini-helium-low",
                tempDir.resolve("w-direct4"), false, false);
        assertEquals(BlockGenEffort.LOW, old8.aiEffort());

        WorkerConfig viaCreate = WorkerConfig.create("127.0.0.1", 0, SECRET, url, "gemini-helium-high",
                tempDir.resolve("w-direct5"), false);
        assertEquals(BlockGenEffort.HIGH, viaCreate.aiEffort());

        WorkerConfig via6 = new WorkerConfig(0, SECRET, url, "custom-model-x",
                tempDir.resolve("w-direct6"), false);
        assertEquals(BlockGenEffort.MEDIUM, via6.aiEffort());
        assertEquals(Path.of("127.0.0.1").toString(), via6.bindHost());
    }

    @Test
    void agLocalClientUsesConfigEffortAsDefault() {
        URI url = URI.create("http://127.0.0.1:28895/v1");
        WorkerConfig heliumMismatch = new WorkerConfig("127.0.0.1", 0, SECRET, url, "gemini-helium-medium",
                tempDir.resolve("w-ag1"), false, false, BlockGenEffort.HIGH);
        AgLocalChatClient heliumClient = new AgLocalChatClient(heliumMismatch);
        assertEquals(BlockGenEffort.HIGH, heliumClient.defaultEffort());
        assertEquals("gemini-helium-high", heliumClient.modelFor(null));
        assertEquals(Duration.ofMillis(180_000), heliumClient.budgetFor(null));
        assertEquals("gemini-helium-low", heliumClient.modelFor(BlockGenEffort.LOW));
        assertEquals(Duration.ofMillis(60_000), heliumClient.budgetFor(BlockGenEffort.LOW));

        WorkerConfig custom = new WorkerConfig("127.0.0.1", 0, SECRET, url, "custom-model-x",
                tempDir.resolve("w-ag2"), false, false, BlockGenEffort.XHIGH);
        AgLocalChatClient customClient = new AgLocalChatClient(custom);
        assertEquals(BlockGenEffort.XHIGH, customClient.defaultEffort());
        assertEquals("custom-model-x", customClient.modelFor(null));
        assertEquals("custom-model-x", customClient.modelFor(BlockGenEffort.LOW));
        assertEquals(Duration.ofMillis(240_000), customClient.budgetFor(null));
        assertEquals(Duration.ofMillis(60_000), customClient.budgetFor(BlockGenEffort.LOW));
    }
}
