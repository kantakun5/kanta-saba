package dev.fugu.proposal.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Regression tests for W4-C fugu-economy-proposal-worker fixes (BUG-060, BUG-098, BUG-099). */
final class WorkerWave4SafetyTest {
    @Test
    void bug060RejectsDefaultAndEmptySecretsAtStartup() {
        assertFalse(EconomyProposalWorkerMain.isAcceptableSecret(null, false));
        assertFalse(EconomyProposalWorkerMain.isAcceptableSecret("", false));
        assertFalse(EconomyProposalWorkerMain.isAcceptableSecret("   ", false));
        assertFalse(EconomyProposalWorkerMain.isAcceptableSecret("dev-only-change-me", false));
        assertTrue(EconomyProposalWorkerMain.isAcceptableSecret("dev-only-change-me", true));
        assertTrue(EconomyProposalWorkerMain.isAcceptableSecret("prod-secret-value", false));

        assertThrows(
                IllegalArgumentException.class,
                () -> EconomyProposalWorkerMain.start(new String[] {"--port", "0", "--secret", ""}));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        EconomyProposalWorkerMain.start(
                                new String[] {"--port", "0", "--secret", "dev-only-change-me"}));
    }

    @Test
    void bug098ReadBodyWithDeadlineEnforcesLimitAndTimeout() throws Exception {
        byte[] ok =
                EconomyProposalWorkerMain.readBodyWithDeadline(
                        new ByteArrayInputStream("hello".getBytes(StandardCharsets.UTF_8)), 10, 2_000L);
        assertEquals("hello", new String(ok, StandardCharsets.UTF_8));

        byte[] tooBig =
                EconomyProposalWorkerMain.readBodyWithDeadline(
                        new ByteArrayInputStream("0123456789X".getBytes(StandardCharsets.UTF_8)),
                        10,
                        2_000L);
        assertNull(tooBig);

        CountDownLatch closed = new CountDownLatch(1);
        InputStream slow =
                new InputStream() {
                    @Override
                    public int read() throws IOException {
                        try {
                            closed.await();
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        throw new IOException("closed");
                    }

                    @Override
                    public void close() {
                        closed.countDown();
                    }
                };
        assertThrows(
                EconomyProposalWorkerMain.BodyTimeoutException.class,
                () -> EconomyProposalWorkerMain.readBodyWithDeadline(slow, 1024, 50L));
    }

    @Test
    void bug099AtomicDiagnosisPreservesPreviousFileOnKeyLeak(@TempDir Path dir) throws Exception {
        Path out = dir.resolve("diagnosis.json");
        EconomyProposalWorkerMain.writeAtomicDiagnosis(out, "{\"ok\":true}", "super-secret-key");
        assertEquals("{\"ok\":true}", Files.readString(out, StandardCharsets.UTF_8));

        assertThrows(
                IllegalStateException.class,
                () ->
                        EconomyProposalWorkerMain.writeAtomicDiagnosis(
                                out, "{\"leaked\":\"super-secret-key\"}", "super-secret-key"));
        // Existing valid file must remain intact.
        assertEquals("{\"ok\":true}", Files.readString(out, StandardCharsets.UTF_8));
    }
}
