package dev.fugu.tv.purchase;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.tv.config.TvBuildMetadata;
import dev.fugu.tv.verify.gate.NamedPipeHmac;
import dev.fugu.tv.verify.gate.VerifyEphemeralPurchaseGate;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class VerifyGateTest {

    @TempDir
    Path temp;

    private static final byte[] SECRET = "test-secret-for-hmac-gate".getBytes(StandardCharsets.UTF_8);
    private static final long PID = 4242L;

    private static final String EXPECTED_SHA = "aabbccddeeff00112233445566778899aabbccddeeff00112233445566778899";

    private VerifyEphemeralPurchaseGate newGate() {
        return new VerifyEphemeralPurchaseGate(TvBuildMetadata.verifyDefault(), () -> true, () -> PID,
                () -> EXPECTED_SHA);
    }

    private VerifyEphemeralPurchaseGate.Inputs inputs(Path root, String phase, String token) throws Exception {
        return inputs(root, phase, token, EXPECTED_SHA, phase, phase, true, true);
    }

    private VerifyEphemeralPurchaseGate.Inputs inputs(Path root, String phase, String token,
            String expectedJarSha256, String envPhase, String intentPhase,
            boolean stageLockVerified, boolean restartEvidenceOk) throws Exception {
        Path stage = Files.createDirectories(root.resolve("stage"));
        Path data = Files.createDirectories(stage.resolve("plugins/FuguTv"));
        return new VerifyEphemeralPurchaseGate.Inputs(
                "run-1", phase, stage, data, root,
                new VerifyEphemeralPurchaseGate.Ports(1126, 25578),
                expectedJarSha256, SECRET, token, true,
                envPhase, intentPhase, stageLockVerified, restartEvidenceOk);
    }

    @Test
    void hmacTokenRoundTripAndTamper() {
        String token = NamedPipeHmac.tokenFor(SECRET, "run-1", "main", PID);
        assertTrue(NamedPipeHmac.verifyToken(SECRET, "run-1", "main", PID, token));
        assertFalse(NamedPipeHmac.verifyToken(SECRET, "run-1", "main", PID, token + "x"));
        assertFalse(NamedPipeHmac.verifyToken(SECRET, "run-1", "restart-check", PID, token));
        assertFalse(NamedPipeHmac.verifyToken(null, "run-1", "main", PID, token));
    }

    @Test
    void gateValidMainAndRestartPhase() throws Exception {
        var gate = newGate();
        String mainToken = NamedPipeHmac.tokenFor(SECRET, "run-1", "main", PID);
        assertEquals(VerifyEphemeralPurchaseGate.Verdict.VALID, gate.validateFresh(inputs(temp, "main", mainToken)));
        assertTrue(gate.validMain(inputs(temp, "main", mainToken)));
        assertEquals("main", gate.phase());

        String restartToken = NamedPipeHmac.tokenFor(SECRET, "run-1", "restart-check", PID);
        assertFalse(gate.validMain(inputs(temp, "restart-check", restartToken)));
        assertTrue(gate.validForPhase(inputs(temp, "restart-check", restartToken), "restart-check"));
    }

    @Test
    void gateRejectsEachCondition() throws Exception {
        String token = NamedPipeHmac.tokenFor(SECRET, "run-1", "main", PID);
        var goodInputs = inputs(temp, "main", token);

        var general = new VerifyEphemeralPurchaseGate(TvBuildMetadata.generalDefault(), () -> true, () -> PID,
                () -> EXPECTED_SHA);
        assertEquals(VerifyEphemeralPurchaseGate.Verdict.INVALID_BUILD_CHANNEL, general.validateFresh(goodInputs));

        var disabled = new VerifyEphemeralPurchaseGate(TvBuildMetadata.verifyDefault(), () -> false, () -> PID,
                () -> EXPECTED_SHA);
        assertEquals(VerifyEphemeralPurchaseGate.Verdict.INVALID_CONFIG, disabled.validateFresh(goodInputs));

        var gate = newGate();
        var wrongPorts = new VerifyEphemeralPurchaseGate.Inputs("run-1", "main", goodInputs.stageDir(),
                goodInputs.pluginDataDir(), goodInputs.allowedRoot(),
                new VerifyEphemeralPurchaseGate.Ports(25565, 25575), EXPECTED_SHA, SECRET, token, true);
        assertEquals(VerifyEphemeralPurchaseGate.Verdict.INVALID_PORTS, gate.validateFresh(wrongPorts));

        Path outside = Files.createDirectories(temp.resolve("outside"));
        var wrongPath = new VerifyEphemeralPurchaseGate.Inputs("run-1", "main", outside,
                goodInputs.pluginDataDir(), temp.resolve("stage").toAbsolutePath(),
                new VerifyEphemeralPurchaseGate.Ports(1126, 25578), EXPECTED_SHA, SECRET, token, true);
        assertEquals(VerifyEphemeralPurchaseGate.Verdict.INVALID_PATH, gate.validateFresh(wrongPath));

        var wrongToken = new VerifyEphemeralPurchaseGate.Inputs("run-1", "main", goodInputs.stageDir(),
                goodInputs.pluginDataDir(), goodInputs.allowedRoot(),
                new VerifyEphemeralPurchaseGate.Ports(1126, 25578), EXPECTED_SHA, SECRET, "deadbeef", true);
        assertEquals(VerifyEphemeralPurchaseGate.Verdict.INVALID_PIPE_HMAC, gate.validateFresh(wrongToken));

        var deadHarness = new VerifyEphemeralPurchaseGate.Inputs("run-1", "main", goodInputs.stageDir(),
                goodInputs.pluginDataDir(), goodInputs.allowedRoot(),
                new VerifyEphemeralPurchaseGate.Ports(1126, 25578), EXPECTED_SHA, SECRET, token, false);
        assertEquals(VerifyEphemeralPurchaseGate.Verdict.INVALID_PIPE_HMAC, gate.validateFresh(deadHarness));

        gate.invalidate();
        assertEquals(VerifyEphemeralPurchaseGate.Verdict.INVALIDATED, gate.validateFresh(goodInputs));
        assertFalse(gate.validMain(goodInputs));
    }

    @Test
    void gateRequiresExpectedJarSha() throws Exception {
        var gate = newGate();
        String token = NamedPipeHmac.tokenFor(SECRET, "run-1", "main", PID);
        assertEquals(VerifyEphemeralPurchaseGate.Verdict.INVALID_JAR_SHA,
                gate.validateFresh(inputs(temp, "main", token, null, "main", "main", true, true)));
        assertEquals(VerifyEphemeralPurchaseGate.Verdict.INVALID_JAR_SHA,
                gate.validateFresh(inputs(temp, "main", token, "  ", "main", "main", true, true)));
        assertEquals(VerifyEphemeralPurchaseGate.Verdict.INVALID_JAR_SHA,
                gate.validateFresh(inputs(temp, "main", token, "deadbeef", "main", "main", true, true)));
        assertEquals(VerifyEphemeralPurchaseGate.Verdict.VALID,
                gate.validateFresh(inputs(temp, "main", token, EXPECTED_SHA, "main", "main", true, true)));
    }

    @Test
    void ownJarShaComputedExactlyOnce() throws Exception {
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var gate = new VerifyEphemeralPurchaseGate(TvBuildMetadata.verifyDefault(), () -> true, () -> PID,
                () -> {
                    calls.incrementAndGet();
                    return EXPECTED_SHA;
                });
        String token = NamedPipeHmac.tokenFor(SECRET, "run-1", "main", PID);
        var good = inputs(temp, "main", token);
        assertEquals(VerifyEphemeralPurchaseGate.Verdict.VALID, gate.validateFresh(good));
        assertEquals(VerifyEphemeralPurchaseGate.Verdict.VALID, gate.validateFresh(good));
        gate.precomputeOwnJarSha();
        assertEquals(VerifyEphemeralPurchaseGate.Verdict.VALID, gate.validateFresh(good));
        assertEquals(1, calls.get(), "own-JAR SHA-256 must be computed once and cached");
    }

    @Test
    void ownJarShaNullResultComputedExactlyOnceUnderConcurrency() throws Exception {
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var gate = new VerifyEphemeralPurchaseGate(TvBuildMetadata.verifyDefault(), () -> true, () -> PID,
                () -> {
                    calls.incrementAndGet();
                    try {
                        Thread.sleep(30L);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return null;
                });
        String token = NamedPipeHmac.tokenFor(SECRET, "run-1", "main", PID);
        var good = inputs(temp, "main", token);
        var threads = new java.util.ArrayList<Thread>();
        var verdicts = new java.util.concurrent.ConcurrentLinkedQueue<
                VerifyEphemeralPurchaseGate.Verdict>();
        for (int i = 0; i < 8; i++) {
            var t = new Thread(() -> verdicts.add(gate.validateFresh(good)));
            threads.add(t);
            t.start();
        }
        for (var t : threads) {
            t.join(5_000L);
        }
        // Null (failed) computation is still cached via the sentinel: one supplier
        // call total, and every concurrent caller fails closed on INVALID_JAR_SHA.
        assertEquals(1, calls.get(), "null own-JAR SHA must be computed once, never re-read");
        assertEquals(8, verdicts.size());
        assertTrue(verdicts.stream().allMatch(
                v -> v == VerifyEphemeralPurchaseGate.Verdict.INVALID_JAR_SHA));
    }

    @Test
    void gatePhaseConditionsCheckedEveryCall() throws Exception {
        var gate = newGate();
        String mainToken = NamedPipeHmac.tokenFor(SECRET, "run-1", "main", PID);
        assertEquals(VerifyEphemeralPurchaseGate.Verdict.INVALID_PHASE,
                gate.validateFresh(inputs(temp, "main", mainToken, EXPECTED_SHA, "restart-check", "main", true, true)));
        assertEquals(VerifyEphemeralPurchaseGate.Verdict.INVALID_PHASE,
                gate.validateFresh(inputs(temp, "main", mainToken, EXPECTED_SHA, "main", "restart-check", true, true)));
        assertEquals(VerifyEphemeralPurchaseGate.Verdict.INVALID_PHASE,
                gate.validateFresh(inputs(temp, "main", mainToken, EXPECTED_SHA, "main", "main", false, true)));
        String restartToken = NamedPipeHmac.tokenFor(SECRET, "run-1", "restart-check", PID);
        assertEquals(VerifyEphemeralPurchaseGate.Verdict.INVALID_PHASE,
                gate.validateFresh(inputs(temp, "restart-check", restartToken, EXPECTED_SHA,
                        "restart-check", "restart-check", true, false)));
        assertEquals(VerifyEphemeralPurchaseGate.Verdict.VALID,
                gate.validateFresh(inputs(temp, "restart-check", restartToken, EXPECTED_SHA,
                        "restart-check", "restart-check", true, true)));
    }

    @Test
    void gatePipeReadBoundedAndAsync() throws Exception {
        var gate = newGate();
        String token = NamedPipeHmac.tokenFor(SECRET, "run-1", "main", PID);
        var good = inputs(temp, "main", token);
        var executor = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            // No pipe server exists for this run id: async validation completes INVALID_PIPE_HMAC
            // instead of blocking on a synchronous main-thread pipe read.
            var verdict = gate.validateFreshBounded(executor, good, 2_000L);
            assertEquals(VerifyEphemeralPurchaseGate.Verdict.INVALID_PIPE_HMAC, verdict);
            assertEquals(null, VerifyEphemeralPurchaseGate.readPipeTokenBounded(
                    Path.of("\\\\.\\pipe\\fugu-tv-verify-no-such-run"), 500L, executor));
        } finally {
            executor.shutdownNow();
        }
        // The async future itself is bounded: orTimeout(2,000ms) maps to INVALID_PIPE_HMAC.
        var asyncExecutor = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            var verdict = gate.validateFreshAsync(asyncExecutor, good)
                    .get(3, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(VerifyEphemeralPurchaseGate.Verdict.INVALID_PIPE_HMAC, verdict);
            assertEquals(dev.fugu.tv.config.TvExecutorFactory.EVIDENCE_IO_DEADLINE_MS,
                    VerifyEphemeralPurchaseGate.PIPE_READ_TIMEOUT_MS);
        } finally {
            asyncExecutor.shutdownNow();
        }
        // Rejected executor: bounded facade maps rejection to INVALID_PIPE_HMAC (never throws).
        var dead = java.util.concurrent.Executors.newSingleThreadExecutor();
        dead.shutdown();
        assertEquals(VerifyEphemeralPurchaseGate.Verdict.INVALID_PIPE_HMAC,
                gate.validateFreshBounded(dead, good, 500L));
    }
}
