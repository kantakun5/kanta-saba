package dev.fugu.minion;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RestoreCoordinatorTest {

    @TempDir Path tempDir;

    private RestoreCoordinator newCoordinator(String name) {
        Path dir = tempDir.resolve(name);
        RestoreCoordinator coordinator =
                new RestoreCoordinator(dir, dir.resolve("anchor/restore-anchor.jsonl"), new FakeExternalProbes());
        coordinator.init();
        coordinator.refreshExternalGenerations();
        return coordinator;
    }

    @Test
    void pendingBlocksRouteUntilConfirmed() throws Exception {
        RestoreCoordinator coordinator = newCoordinator("a");
        var gate = coordinator.gate();
        assertTrue(gate.blockReason("upgrade").isEmpty());
        assertTrue(gate.anchorPending("upgrade:intent-1", "upgrade", "digest-1", "core,ax,fugu"));
        assertTrue(gate.blockReason("upgrade").isPresent());
        assertTrue(gate.blockReason("xp-grant").isEmpty());
        assertTrue(
                coordinator
                        .gate()
                        .anchorConfirmed("upgrade:intent-1", "upgrade", "digest-1", null, 0L, null, null));
        assertTrue(gate.blockReason("upgrade").isEmpty());
    }

    @Test
    void stalePrefixIsDetectedAfterRollback() throws Exception {
        RestoreCoordinator coordinator = newCoordinator("b");
        Path storeFile = tempDir.resolve("b/store.jsonl");
        ChainedLedger store = new ChainedLedger(storeFile, coordinator.generationId());
        store.append("{\"n\":1}");
        var second = store.append("{\"n\":2}");
        coordinator.registerStore("evidence", store);
        assertTrue(
                coordinator
                        .gate()
                        .anchorConfirmed("op-1", "upgrade", "d", "evidence", second.seq(), second.thisHash(), null));
        // Roll back the local file to the first line only (valid prefix, older than anchor head).
        List<String> lines = Files.readAllLines(storeFile, StandardCharsets.UTF_8);
        Files.write(storeFile, List.of(lines.get(0)), StandardCharsets.UTF_8);
        assertTrue(coordinator.gate().blockReason("upgrade").isPresent());
    }

    @Test
    void sameLengthDifferentContentIsDetected() throws Exception {
        RestoreCoordinator coordinator = newCoordinator("c");
        Path storeA = tempDir.resolve("c/a.jsonl");
        Path storeB = tempDir.resolve("c/b.jsonl");
        ChainedLedger a = new ChainedLedger(storeA, coordinator.generationId());
        var entry = a.append("{\"n\":1}");
        coordinator.registerStore("evidence", a);
        assertTrue(
                coordinator
                        .gate()
                        .anchorConfirmed("op-1", "upgrade", "d", "evidence", entry.seq(), entry.thisHash(), null));
        ChainedLedger b = new ChainedLedger(storeB, coordinator.generationId());
        b.append("{\"n\":999}");
        coordinator.registerStore("evidence", b);
        assertTrue(coordinator.gate().blockReason("upgrade").isPresent());
    }

    @Test
    void corruptManifestBlocksEverything() throws Exception {
        Path dir = tempDir.resolve("d");
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("restore-generation.json"), "not json", StandardCharsets.UTF_8);
        RestoreCoordinator coordinator =
                new RestoreCoordinator(dir, dir.resolve("anchor.jsonl"), new FakeExternalProbes());
        coordinator.init();
        assertFalse(coordinator.manifestOk());
        assertTrue(coordinator.gate().blockReason("upgrade").isPresent());
        assertFalse(coordinator.gate().anchorPending("op", "upgrade", "d", "core"));
    }

    @Test
    void unwiredOrUnrefreshedProbesBlock() throws Exception {
        Path dir = tempDir.resolve("e");
        RestoreCoordinator unwired = new RestoreCoordinator(dir, dir.resolve("anchor.jsonl"));
        unwired.init();
        assertTrue(unwired.gate().blockReason("upgrade").isPresent(), "null probes must block");

        RestoreCoordinator unrefreshed =
                new RestoreCoordinator(
                        tempDir.resolve("f"), tempDir.resolve("f/anchor.jsonl"), new FakeExternalProbes());
        unrefreshed.init();
        assertTrue(unrefreshed.gate().blockReason("upgrade").isPresent(), "never-refreshed probes must block");
    }

    @Test
    void coreGenerationRegressionBlocksAfterPinning() throws Exception {
        Path dir = tempDir.resolve("g");
        FakeExternalProbes probes = new FakeExternalProbes();
        RestoreCoordinator coordinator =
                new RestoreCoordinator(dir, dir.resolve("anchor.jsonl"), probes);
        coordinator.init();
        coordinator.refreshExternalGenerations();
        assertTrue(coordinator.gate().blockReason("upgrade").isEmpty());
        probes.coreGen = 6L; // pinned 7 -> mismatch
        coordinator.refreshExternalGenerations();
        assertTrue(coordinator.gate().blockReason("upgrade").isPresent());
    }

    @Test
    void lifeGenerationRegressionBlocksAfterPinning() throws Exception {
        Path dir = tempDir.resolve("h");
        FakeExternalProbes probes = new FakeExternalProbes();
        RestoreCoordinator coordinator =
                new RestoreCoordinator(dir, dir.resolve("anchor.jsonl"), probes);
        coordinator.init();
        coordinator.refreshExternalGenerations();
        assertTrue(coordinator.gate().blockReason("upgrade").isEmpty());
        probes.lifeSeq = 9L; // pinned 10 -> rollback
        coordinator.refreshExternalGenerations();
        assertTrue(coordinator.gate().blockReason("upgrade").isPresent());
    }

    @Test
    void axProbeUnavailableBlocks() throws Exception {
        Path dir = tempDir.resolve("i");
        FakeExternalProbes probes = new FakeExternalProbes();
        probes.ax = false;
        RestoreCoordinator coordinator =
                new RestoreCoordinator(dir, dir.resolve("anchor.jsonl"), probes);
        coordinator.init();
        coordinator.refreshExternalGenerations();
        assertTrue(coordinator.gate().blockReason("upgrade").isPresent());
    }
}
