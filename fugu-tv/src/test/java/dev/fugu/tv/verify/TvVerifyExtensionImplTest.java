package dev.fugu.tv.verify;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.fugu.tv.config.TvBuildMetadata;
import dev.fugu.tv.verify.cmd.TvVerifyExtensionImpl;
import dev.fugu.tv.verify.gate.NamedPipeHmac;
import dev.fugu.tv.verify.gate.VerifyEphemeralPurchaseGate;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TvVerifyExtensionImplTest {

    @TempDir
    Path temp;

    @Test
    void noArgExtensionIsFailClosed() {
        var impl = new TvVerifyExtensionImpl();
        assertEquals("TvVerifyExtensionImpl", impl.extensionId());
        assertTrue(impl.isVerifyExtensionPresent());
        assertFalse(impl.gateValidMain());
        assertFalse(impl.gateValidForPhase("main"));
    }

    @Test
    void boundValidatorFreshPerCall() {
        var impl = new TvVerifyExtensionImpl(TvBuildMetadata.verifyDefault(),
                phase -> "main".equals(phase), () -> "main");
        assertTrue(impl.gateValidMain());
        assertFalse(impl.gateValidForPhase("restart-check"));
        assertEquals("main", impl.gatePhase());
    }

    @Test
    void realGateBindingWithNamedPipeToken() throws Exception {
        Path root = temp.toAbsolutePath().toRealPath();
        Path stage = Files.createDirectories(root.resolve("stage"));
        Path data = Files.createDirectories(root.resolve("data"));
        byte[] secret = "test-secret".getBytes(StandardCharsets.UTF_8);
        long pid = ProcessHandle.current().pid();
        // SHA-supplying ctor (14-element Inputs): the expected JAR SHA-256 is
        // mandatory and must equal the gate's own-JAR supplier value.
        String expectedSha = "0123456789abcdef".repeat(4);
        var gate = new VerifyEphemeralPurchaseGate(TvBuildMetadata.verifyDefault(), () -> true,
                null, () -> expectedSha);
        String token = NamedPipeHmac.tokenFor(secret, "run-1", "main", pid);
        var inputs = new VerifyEphemeralPurchaseGate.Inputs(
                "run-1", "main", stage, data, root,
                new VerifyEphemeralPurchaseGate.Ports(
                        VerifyEphemeralPurchaseGate.DEDICATED_SERVER_PORT,
                        VerifyEphemeralPurchaseGate.DEDICATED_RCON_PORT),
                expectedSha, secret, token, true, "main", "main", true, true);
        assertEquals(14, VerifyEphemeralPurchaseGate.Inputs.class.getRecordComponents().length);
        var impl = new TvVerifyExtensionImpl(gate, () -> inputs);
        assertTrue(impl.gateValidMain());
        assertTrue(impl.gateValidForPhase("main"));
        assertFalse(impl.gateValidForPhase("restart-check"));
        assertEquals("main", impl.gatePhase());

        String restartToken = NamedPipeHmac.tokenFor(secret, "run-1", "restart-check", pid);
        var badInputs = new VerifyEphemeralPurchaseGate.Inputs(
                "run-1", "restart-check", stage, data, root,
                new VerifyEphemeralPurchaseGate.Ports(1126, 25578),
                expectedSha, secret, restartToken, true, "restart-check", "restart-check", true, true);
        var impl2 = new TvVerifyExtensionImpl(gate, () -> badInputs);
        assertFalse(impl2.gateValidMain());
        assertTrue(impl2.gateValidForPhase("restart-check"));

        // A mismatched expected SHA fails closed (INVALID_JAR_SHA).
        var wrongShaInputs = new VerifyEphemeralPurchaseGate.Inputs(
                "run-1", "main", stage, data, root,
                new VerifyEphemeralPurchaseGate.Ports(1126, 25578),
                "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff",
                secret, token, true, "main", "main", true, true);
        var impl3 = new TvVerifyExtensionImpl(gate, () -> wrongShaInputs);
        assertFalse(impl3.gateValidMain());
    }

    @Test
    void asyncGateValidationRunsOnSuppliedExecutor() throws Exception {
        var impl = new TvVerifyExtensionImpl(TvBuildMetadata.verifyDefault(),
                phase -> "main".equals(phase), () -> "main");
        ExecutorService exec = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "test-evidence-io");
            t.setDaemon(true);
            return t;
        });
        try {
            assertTrue(impl.gateValidForPhaseAsync(exec, "main").get(5, TimeUnit.SECONDS));
            assertFalse(impl.gateValidForPhaseAsync(exec, "restart-check").get(5, TimeUnit.SECONDS));
            assertFalse(impl.gateValidForPhaseAsync(exec, "").get(5, TimeUnit.SECONDS));
        } finally {
            exec.shutdownNow();
        }
    }
}
