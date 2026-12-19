package dev.fugu.tv.verify.gate;

import dev.fugu.tv.config.TvBuildMetadata;
import dev.fugu.tv.config.TvExecutorFactory;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * Ephemeral verify-purchase gate (verify JAR only). Every call re-validates all
 * five conditions fresh; a past VALID result is never reused after invalidation.
 * Conditions: JAR build channel + config enabled, dedicated ports 1126/25578,
 * disposable real-path containment, launch-intent/env phase agreement, and the
 * named-pipe HMAC token bound to (outerRunId, phase, pid).
 */
public final class VerifyEphemeralPurchaseGate {

    public enum Verdict {
        VALID, INVALID_BUILD_CHANNEL, INVALID_CONFIG, INVALID_PORTS,
        INVALID_PATH, INVALID_PHASE, INVALID_JAR_SHA, INVALID_PIPE_HMAC, INVALIDATED
    }

    public record Ports(int serverPort, int rconPort) {}

    /**
     * Fresh-validation inputs. Besides the original snapshot fields, every call
     * re-checks the environment phase, the launch-intent phase, the harness stage
     * lock attestation and (for restart-check) the previous-evidence condition.
     * The legacy 10-argument constructor is kept for B3 compile compatibility: it
     * derives env/intent phase from the single phase field (the only consistent
     * reading) and marks the stage lock / restart evidence as already attested by
     * the legacy caller; production wiring must use the full constructor.
     */
    public record Inputs(
            String outerRunId, String phase, Path stageDir, Path pluginDataDir, Path allowedRoot,
            Ports ports, String expectedJarSha256, byte[] pipeSecret, String pipeToken,
            boolean harnessProcessAlive, String envPhase, String intentPhase,
            boolean stageLockVerified, boolean restartEvidenceOk) {

        public Inputs(String outerRunId, String phase, Path stageDir, Path pluginDataDir, Path allowedRoot,
                Ports ports, String expectedJarSha256, byte[] pipeSecret, String pipeToken,
                boolean harnessProcessAlive) {
            this(outerRunId, phase, stageDir, pluginDataDir, allowedRoot, ports, expectedJarSha256,
                    pipeSecret, pipeToken, harnessProcessAlive, phase, phase, true, true);
        }

        /** Copy with a freshly read pipe token (used by the async pipe validation path). */
        public Inputs withPipeToken(String freshToken) {
            return new Inputs(outerRunId, phase, stageDir, pluginDataDir, allowedRoot, ports,
                    expectedJarSha256, pipeSecret, freshToken, harnessProcessAlive,
                    envPhase, intentPhase, stageLockVerified, restartEvidenceOk);
        }
    }

    public static final int DEDICATED_SERVER_PORT = 1126;
    public static final int DEDICATED_RCON_PORT = 25578;
    /** Bounded named-pipe read deadline (= evidence-io deadline); timeout is INVALID_PIPE_HMAC. */
    public static final long PIPE_READ_TIMEOUT_MS = TvExecutorFactory.EVIDENCE_IO_DEADLINE_MS;

    private final TvBuildMetadata metadata;
    private final BooleanSupplier verifyConfigEnabled;
    private final LongSupplier pidSupplier;
    private final Supplier<String> ownJarShaSupplier;
    private final AtomicBoolean invalidated = new AtomicBoolean(false);
    private volatile String lastPhase = "";
    /**
     * Own-JAR SHA-256 computed exactly once (warmed on tv-evidence-io at startup);
     * never re-read per call. {@link #ownJarShaComputed} is the single-flight
     * sentinel: once the first computation finishes (including a null/blank
     * failure result), no caller ever recomputes or re-reads the JAR.
     */
    private volatile String ownJarShaCache;
    private volatile boolean ownJarShaComputed;
    private final Object ownJarShaLock = new Object();

    public VerifyEphemeralPurchaseGate(TvBuildMetadata metadata, BooleanSupplier verifyConfigEnabled,
            LongSupplier pidSupplier) {
        this(metadata, verifyConfigEnabled, pidSupplier, null);
    }

    public VerifyEphemeralPurchaseGate(TvBuildMetadata metadata, BooleanSupplier verifyConfigEnabled,
            LongSupplier pidSupplier, Supplier<String> ownJarShaSupplier) {
        this.metadata = metadata == null ? TvBuildMetadata.generalDefault() : metadata;
        this.verifyConfigEnabled = verifyConfigEnabled == null ? () -> false : verifyConfigEnabled;
        this.pidSupplier = pidSupplier == null ? () -> ProcessHandle.current().pid() : pidSupplier;
        this.ownJarShaSupplier = ownJarShaSupplier == null ? this::computeOwnJarSha256 : ownJarShaSupplier;
    }

    /**
     * Computes and caches the own-JAR SHA-256 exactly once. Startup wiring submits
     * this on tv-evidence-io so no validation call (least of all a main-thread one)
     * ever performs the full JAR read.
     */
    public void precomputeOwnJarSha() {
        ownJarSha256();
    }

    public VerifyEphemeralPurchaseGate(TvBuildMetadata metadata, BooleanSupplier verifyConfigEnabled) {
        this(metadata, verifyConfigEnabled, null);
    }

    public void invalidate() {
        invalidated.set(true);
    }

    public boolean isInvalidated() {
        return invalidated.get();
    }

    public String phase() {
        return lastPhase;
    }

    /** Windows named-pipe path for the harness pipe server of this run. */
    public static Path namedPipePath(String outerRunId) {
        String safe = outerRunId == null ? "unknown" : outerRunId.replaceAll("[^A-Za-z0-9_-]", "_");
        return Path.of("\\\\.\\pipe\\fugu-tv-verify-" + safe);
    }

    /**
     * Reads one token line from the Windows named pipe; intended for tv-evidence-io.
     * A single bounded chunk read (no read-until-EOF): the token line is the first
     * line of the first chunk. Callers needing a hard deadline use
     * {@link #readPipeTokenBounded} / {@link #validateFreshAsync}.
     */
    public static Supplier<String> pipeTokenSupplier(Path pipePath) {
        return () -> {
            try (var in = Files.newInputStream(pipePath)) {
                byte[] buf = new byte[8192];
                int n = in.read(buf);
                if (n <= 0) {
                    return null;
                }
                String text = new String(buf, 0, n, StandardCharsets.UTF_8).trim();
                int nl = text.indexOf('\n');
                String token = nl >= 0 ? text.substring(0, nl).trim() : text;
                return token.isEmpty() ? null : token;
            } catch (IOException e) {
                return null;
            }
        };
    }

    /**
     * Reads the pipe token with a bounded wait of at most {@code timeoutMs};
     * timeout/interrupt/OSError yields null (caller maps it to INVALID_PIPE_HMAC).
     * The actual read always runs on a throwaway daemon thread (see
     * {@link #readPipeTokenOnDaemon}): a blocking named-pipe read can therefore
     * never pin the calling thread — including a single-thread tv-evidence-io
     * worker — past {@code timeoutMs}. The {@code executor} parameter is retained
     * only for call-site compatibility and is ignored.
     */
    public static String readPipeTokenBounded(Path pipePath, long timeoutMs, ExecutorService executor) {
        if (pipePath == null) {
            return null;
        }
        // The read itself runs on a disposable daemon thread: a blocking pipe read can
        // never pin the (possibly single-thread tv-evidence-io) caller past timeoutMs.
        return readPipeTokenOnDaemon(pipePath, timeoutMs);
    }

    /**
     * Reads one pipe token on a throwaway daemon thread, waiting at most
     * {@code timeoutMs} (bounded {@code get}); timeout/interrupt maps to null.
     */
    private static String readPipeTokenOnDaemon(Path pipePath, long timeoutMs) {
        CompletableFuture<String> slot = new CompletableFuture<>();
        Thread reader = new Thread(() -> {
            String token;
            try {
                token = pipeTokenSupplier(pipePath).get();
            } catch (Throwable e) {
                token = null;
            }
            slot.complete(token);
        }, "tv-pipe-read");
        reader.setDaemon(true);
        reader.start();
        try {
            return slot.get(Math.max(1L, timeoutMs), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            reader.interrupt();
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            reader.interrupt();
            return null;
        } catch (Exception e) {
            reader.interrupt();
            return null;
        }
    }

    /**
     * Async fresh validation for tv-evidence-io: the pipe token is read from the
     * harness named pipe inside the supplied executor (never on the Paper main
     * thread) and every other condition is re-validated with that fresh token.
     * Callers must bound their wait (e.g. 2,000ms); an unreadable/timed-out pipe
     * yields INVALID_PIPE_HMAC.
     */
    public CompletableFuture<Verdict> validateFreshAsync(ExecutorService executor, Inputs in) {
        if (executor == null || in == null) {
            return CompletableFuture.completedFuture(Verdict.INVALID_PIPE_HMAC);
        }
        try {
            // The pipe read runs on a disposable daemon thread with a bounded get, so a
            // stuck pipe read never blocks the evidence executor indefinitely; the whole
            // future additionally carries a 2,000ms orTimeout mapped to INVALID_PIPE_HMAC.
            return CompletableFuture.supplyAsync(() -> {
                String freshToken = readPipeTokenOnDaemon(namedPipePath(in.outerRunId()), PIPE_READ_TIMEOUT_MS);
                if (freshToken == null) {
                    return Verdict.INVALID_PIPE_HMAC;
                }
                return validateFresh(in.withPipeToken(freshToken));
            }, executor).orTimeout(PIPE_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    .exceptionally(e -> Verdict.INVALID_PIPE_HMAC);
        } catch (RuntimeException e) {
            return CompletableFuture.completedFuture(Verdict.INVALID_PIPE_HMAC);
        }
    }

    /**
     * Bounded synchronous facade over {@link #validateFreshAsync}: waits at most
     * {@code timeoutMs} and maps timeout/rejection to INVALID_PIPE_HMAC. Suitable
     * for non-main threads; the submitted work itself runs on {@code executor}.
     */
    public Verdict validateFreshBounded(ExecutorService executor, Inputs in, long timeoutMs) {
        try {
            return validateFreshAsync(executor, in).get(Math.max(1L, timeoutMs), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            return Verdict.INVALID_PIPE_HMAC;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Verdict.INVALID_PIPE_HMAC;
        } catch (Exception e) {
            return Verdict.INVALID_PIPE_HMAC;
        }
    }

    public Verdict validateFresh(Inputs in) {
        if (invalidated.get()) {
            lastPhase = "";
            return Verdict.INVALIDATED;
        }
        if (!metadata.verifyHarnessCompiled()
                || !TvBuildMetadata.CHANNEL_VERIFY.equals(metadata.releaseChannel())) {
            return Verdict.INVALID_BUILD_CHANNEL;
        }
        if (!verifyConfigEnabled.getAsBoolean()) {
            return Verdict.INVALID_CONFIG;
        }
        if (in == null || in.ports() == null
                || in.ports().serverPort() != DEDICATED_SERVER_PORT
                || in.ports().rconPort() != DEDICATED_RCON_PORT) {
            return Verdict.INVALID_PORTS;
        }
        try {
            Path root = in.allowedRoot() == null ? null : in.allowedRoot().toRealPath();
            Path data = in.pluginDataDir() == null ? null : in.pluginDataDir().toRealPath();
            Path stage = in.stageDir() == null ? null : in.stageDir().toRealPath();
            if (root == null || data == null || stage == null
                    || !data.startsWith(root) || !stage.startsWith(root)) {
                return Verdict.INVALID_PATH;
            }
        } catch (IOException e) {
            return Verdict.INVALID_PATH;
        }
        if (!"main".equals(in.phase()) && !"restart-check".equals(in.phase())) {
            return Verdict.INVALID_PHASE;
        }
        // Environment phase and launch-intent phase must both equal the claimed phase (fresh, every call).
        if (!in.phase().equals(in.envPhase()) || !in.phase().equals(in.intentPhase())) {
            return Verdict.INVALID_PHASE;
        }
        if (!in.stageLockVerified()) {
            return Verdict.INVALID_PHASE;
        }
        if ("restart-check".equals(in.phase()) && !in.restartEvidenceOk()) {
            return Verdict.INVALID_PHASE;
        }
        if (!in.harnessProcessAlive()) {
            return Verdict.INVALID_PIPE_HMAC;
        }
        // Expected JAR SHA-256 is mandatory: absent/blank is a fail-closed INVALID_JAR_SHA.
        if (in.expectedJarSha256() == null || in.expectedJarSha256().isBlank()) {
            return Verdict.INVALID_JAR_SHA;
        }
        String actualJarSha = ownJarSha256();
        if (actualJarSha == null || !actualJarSha.equalsIgnoreCase(in.expectedJarSha256().trim())) {
            return Verdict.INVALID_JAR_SHA;
        }
        if (!NamedPipeHmac.verifyToken(in.pipeSecret(), in.outerRunId(), in.phase(), pidSupplier.getAsLong(), in.pipeToken())) {
            return Verdict.INVALID_PIPE_HMAC;
        }
        lastPhase = in.phase();
        return Verdict.VALID;
    }

    /** Fresh VALID && phase=main check (used before every new external send). */
    public boolean validMain(Inputs in) {
        return validateFresh(in) == Verdict.VALID && "main".equals(lastPhase);
    }

    public boolean validForPhase(Inputs in, String phase) {
        return validateFresh(in) == Verdict.VALID && java.util.Objects.equals(phase, lastPhase);
    }

    /**
     * Single-flight cached-once accessor: concurrent callers serialize on
     * {@link #ownJarShaLock}, the supplier runs at most once, and the sentinel
     * ({@link #ownJarShaComputed}) caches even a null/blank result so a failed
     * computation never triggers a duplicate JAR read on a later call.
     */
    private String ownJarSha256() {
        if (ownJarShaComputed) {
            return ownJarShaCache;
        }
        synchronized (ownJarShaLock) {
            if (!ownJarShaComputed) {
                String computed = ownJarShaSupplier.get();
                ownJarShaCache = computed != null && !computed.isBlank() ? computed : null;
                ownJarShaComputed = true;
            }
            return ownJarShaCache;
        }
    }

    private String computeOwnJarSha256() {
        try {
            var source = VerifyEphemeralPurchaseGate.class.getProtectionDomain().getCodeSource();
            if (source == null || source.getLocation() == null) {
                return null;
            }
            Path jar = Path.of(source.getLocation().toURI());
            if (!Files.isRegularFile(jar)) {
                return null;
            }
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(jar));
            return HexFormat.of().formatHex(digest);
        } catch (Exception e) {
            return null;
        }
    }
}
