package dev.fugu.jukebox.ingest;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Hardened external process-tree executor (JB-01 / JB-03).
 * - Direct ProcessBuilder(List<String>), zero shell invocation
 * - Minimal sanitized environment (NO secrets leaked)
 * - Separate bounded drain threads (64 KiB cap) preventing stdout/stderr pipe deadlocks
 * - Wall-clock deadline and cancellation token
 * - Recursive ProcessHandle.descendants() termination + Windows taskkill /F /T /PID fallback + waitFor
 */
public final class ProcessTreeRunner {
    public static final int DEFAULT_MAX_OUTPUT_BYTES = 64 * 1024;
    private static final boolean IS_WINDOWS = System.getProperty("os.name", "")
            .toLowerCase(Locale.ROOT)
            .contains("win");
    private static final List<String> SAFE_ENV_KEYS_WINDOWS = List.of(
            "PATH", "Path", "SYSTEMROOT", "SystemRoot", "WINDIR", "PATHEXT", "COMSPEC"
    );
    private static final List<String> SAFE_ENV_KEYS_POSIX = List.of(
            "PATH", "LANG", "LC_ALL", "HOME"
    );

    @FunctionalInterface
    public interface StdoutStreamConsumer<T> {
        T consume(InputStream stdout) throws IOException;
    }

    public static final class CancellationToken {
        private final AtomicBoolean cancelled = new AtomicBoolean(false);
        private final AtomicReference<Process> activeProcess = new AtomicReference<>();

        public void cancel() {
            cancelled.set(true);
            Process p = activeProcess.get();
            if (p != null) {
                killProcessTree(p);
            }
        }

        public boolean isCancelled() {
            return cancelled.get();
        }

        public AtomicBoolean cancelledFlag() {
            return cancelled;
        }

        void attach(Process p) {
            activeProcess.set(p);
            if (cancelled.get() && p != null) {
                killProcessTree(p);
            }
        }

        void detach(Process p) {
            activeProcess.compareAndSet(p, null);
        }
    }

    public record ProcessResult(
            int exitCode,
            boolean timedOut,
            boolean cancelled,
            String stdout,
            String stderr,
            boolean stdoutTruncated,
            boolean stderrTruncated
    ) {
        public boolean success() {
            return !timedOut && !cancelled && exitCode == 0;
        }
    }

    public record StreamingResult<T>(
            int exitCode,
            boolean timedOut,
            boolean cancelled,
            T value,
            String stderr,
            IOException streamError
    ) {
        public boolean success() {
            return !timedOut && !cancelled && exitCode == 0 && streamError == null;
        }
    }

    private ProcessTreeRunner() {
    }

    /**
     * Produces a minimal sanitized environment map containing only basic OS path/temp variables.
     */
    public static Map<String, String> buildSanitizedEnvironment(Path tempDir) {
        Map<String, String> sysEnv = System.getenv();
        Map<String, String> clean = new LinkedHashMap<>();
        List<String> keys = IS_WINDOWS ? SAFE_ENV_KEYS_WINDOWS : SAFE_ENV_KEYS_POSIX;
        for (String key : keys) {
            String val = sysEnv.get(key);
            if (val != null && !val.isEmpty()) {
                clean.put(key, val);
            }
        }
        if (tempDir != null) {
            String tmpStr = tempDir.toAbsolutePath().normalize().toString();
            clean.put("TEMP", tmpStr);
            clean.put("TMP", tmpStr);
            clean.put("TMPDIR", tmpStr);
        }
        clean.put("NO_COLOR", "1");
        return clean;
    }

    public static ProcessResult run(
            List<String> command,
            Path workDir,
            Duration timeout,
            CancellationToken cancelToken,
            int maxStdoutBytes
    ) throws IOException {
        Objects.requireNonNull(command, "command");
        if (command.isEmpty()) {
            throw new IllegalArgumentException("command must not be empty");
        }
        if (cancelToken != null && cancelToken.isCancelled()) {
            return new ProcessResult(-1, false, true, "", "", false, false);
        }
        long timeoutMs = timeout == null ? 0L : timeout.toMillis();
        if (timeoutMs <= 0L) {
            return new ProcessResult(-1, true, false, "", "deadline exceeded", false, false);
        }
        int outCap = maxStdoutBytes > 0 ? maxStdoutBytes : DEFAULT_MAX_OUTPUT_BYTES;
        Process process = startProcess(command, workDir);
        if (cancelToken != null) {
            cancelToken.attach(process);
        }
        BoundedDrain stdoutDrain = new BoundedDrain(process.getInputStream(), outCap);
        BoundedDrain stderrDrain = new BoundedDrain(process.getErrorStream(), DEFAULT_MAX_OUTPUT_BYTES);
        Thread outThread = Thread.ofVirtual().name("fugu-proc-stdout").start(stdoutDrain);
        Thread errThread = Thread.ofVirtual().name("fugu-proc-stderr").start(stderrDrain);

        boolean timedOut = false;
        boolean cancelled = false;
        int exitCode = -1;
        try {
            long deadlineNs = System.nanoTime() + timeoutMs * 1_000_000L;
            while (true) {
                if (cancelToken != null && cancelToken.isCancelled()) {
                    cancelled = true;
                    killProcessTree(process);
                    break;
                }
                long remainingMs = (deadlineNs - System.nanoTime()) / 1_000_000L;
                if (remainingMs <= 0L) {
                    timedOut = true;
                    killProcessTree(process);
                    break;
                }
                long step = Math.min(200L, remainingMs);
                try {
                    if (process.waitFor(step, TimeUnit.MILLISECONDS)) {
                        exitCode = process.exitValue();
                        break;
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    cancelled = true;
                    killProcessTree(process);
                    break;
                }
            }
            joinQuietly(outThread, 2_000L);
            joinQuietly(errThread, 2_000L);
        } finally {
            if (process.isAlive()) {
                killProcessTree(process);
            }
            if (cancelToken != null) {
                cancelToken.detach(process);
            }
        }
        return new ProcessResult(
                exitCode,
                timedOut,
                cancelled,
                stdoutDrain.asUtf8(),
                stderrDrain.asUtf8(),
                stdoutDrain.truncated,
                stderrDrain.truncated
        );
    }

    /**
     * Runs a command and streams stdout directly into {@code stdoutConsumer} (e.g. ffmpeg PCM -> ServerFftAnalyzer)
     * while draining stderr into a bounded 64 KiB buffer.
     */
    public static <T> StreamingResult<T> runStreamingStdout(
            List<String> command,
            Path workDir,
            Duration timeout,
            CancellationToken cancelToken,
            StdoutStreamConsumer<T> stdoutConsumer
    ) throws IOException {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(stdoutConsumer, "stdoutConsumer");
        if (cancelToken != null && cancelToken.isCancelled()) {
            return new StreamingResult<>(-1, false, true, null, "", null);
        }
        long timeoutMs = timeout == null ? 0L : timeout.toMillis();
        if (timeoutMs <= 0L) {
            return new StreamingResult<>(-1, true, false, null, "deadline exceeded", null);
        }
        Process process = startProcess(command, workDir);
        if (cancelToken != null) {
            cancelToken.attach(process);
        }
        BoundedDrain stderrDrain = new BoundedDrain(process.getErrorStream(), DEFAULT_MAX_OUTPUT_BYTES);
        Thread errThread = Thread.ofVirtual().name("fugu-proc-stderr").start(stderrDrain);

        AtomicReference<T> resultRef = new AtomicReference<>();
        AtomicReference<IOException> ioErrRef = new AtomicReference<>();
        Thread consumerThread = Thread.ofVirtual().name("fugu-proc-stream").start(() -> {
            try (InputStream in = process.getInputStream()) {
                resultRef.set(stdoutConsumer.consume(in));
            } catch (IOException e) {
                ioErrRef.set(e);
            }
        });

        boolean timedOut = false;
        boolean cancelled = false;
        int exitCode = -1;
        try {
            long deadlineNs = System.nanoTime() + timeoutMs * 1_000_000L;
            while (true) {
                if (cancelToken != null && cancelToken.isCancelled()) {
                    cancelled = true;
                    killProcessTree(process);
                    break;
                }
                long remainingMs = (deadlineNs - System.nanoTime()) / 1_000_000L;
                if (remainingMs <= 0L) {
                    timedOut = true;
                    killProcessTree(process);
                    break;
                }
                long step = Math.min(200L, remainingMs);
                try {
                    if (process.waitFor(step, TimeUnit.MILLISECONDS)) {
                        exitCode = process.exitValue();
                        break;
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    cancelled = true;
                    killProcessTree(process);
                    break;
                }
            }
            joinQuietly(consumerThread, 5_000L);
            joinQuietly(errThread, 2_000L);
        } finally {
            if (process.isAlive()) {
                killProcessTree(process);
            }
            if (cancelToken != null) {
                cancelToken.detach(process);
            }
        }
        return new StreamingResult<>(
                exitCode,
                timedOut,
                cancelled,
                resultRef.get(),
                stderrDrain.asUtf8(),
                ioErrRef.get()
        );
    }

    /**
     * Terminates a process and all its recursive descendants with a bounded convergence loop
     * + Windows taskkill /F /T /PID + waitFor so children spawned during kill never escape (JB-20).
     */
    public static void killProcessTree(Process process) {
        if (process == null) {
            return;
        }
        ProcessHandle root = process.toHandle();
        Set<ProcessHandle> knownHandles = new LinkedHashSet<>();

        // Initial graceful destroy pass
        List<ProcessHandle> initial = collectDescendantsNewestFirst(root);
        knownHandles.addAll(initial);
        for (ProcessHandle child : initial) {
            try {
                child.destroy();
            } catch (Exception ignored) {
            }
        }
        try {
            process.destroy();
        } catch (Exception ignored) {
        }
        try {
            if (process.waitFor(150L, TimeUnit.MILLISECONDS)) {
                List<ProcessHandle> remaining = collectDescendantsNewestFirst(root);
                if (remaining.isEmpty() && knownHandles.stream().noneMatch(ProcessHandle::isAlive)) {
                    return;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }

        // Bounded 3-iteration convergence loop so children spawned mid-kill cannot escape (JB-20)
        for (int iter = 0; iter < 3; iter++) {
            List<ProcessHandle> current = collectDescendantsNewestFirst(root);
            knownHandles.addAll(current);

            for (ProcessHandle child : current) {
                try {
                    if (child.isAlive()) {
                        child.destroyForcibly();
                    }
                } catch (Exception ignored) {
                }
            }
            for (ProcessHandle known : knownHandles) {
                try {
                    if (known.isAlive()) {
                        known.destroyForcibly();
                    }
                } catch (Exception ignored) {
                }
            }
            try {
                if (process.isAlive()) {
                    process.destroyForcibly();
                }
            } catch (Exception ignored) {
            }

            if (IS_WINDOWS) {
                if (process.isAlive() || !current.isEmpty()) {
                    runTaskkillTree(root.pid());
                }
                for (ProcessHandle known : knownHandles) {
                    if (known.isAlive()) {
                        runTaskkillTree(known.pid());
                    }
                }
            }

            try {
                process.waitFor(100L, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }

            List<ProcessHandle> remaining = collectDescendantsNewestFirst(root);
            boolean anyKnownAlive = knownHandles.stream().anyMatch(ProcessHandle::isAlive);
            if (!process.isAlive() && remaining.isEmpty() && !anyKnownAlive) {
                break;
            }
            if (iter < 2) {
                try {
                    Thread.sleep(100L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }

        try {
            process.waitFor(5L, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static List<ProcessHandle> collectDescendantsNewestFirst(ProcessHandle root) {
        List<ProcessHandle> descendants = new ArrayList<>();
        try {
            root.descendants().forEach(descendants::add);
        } catch (Exception ignored) {
        }
        descendants.sort(Comparator.comparingLong(ProcessHandle::pid).reversed());
        return descendants;
    }

    private static void runTaskkillTree(long pid) {
        try {
            Process killer = new ProcessBuilder("taskkill", "/F", "/T", "/PID", Long.toString(pid))
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            killer.waitFor(3L, TimeUnit.SECONDS);
        } catch (Exception ignored) {
        }
    }

    private static Process startProcess(List<String> command, Path workDir) throws IOException {
        ProcessBuilder pb = new ProcessBuilder(command);
        if (workDir != null) {
            pb.directory(workDir.toFile());
        }
        Map<String, String> env = pb.environment();
        env.clear();
        env.putAll(buildSanitizedEnvironment(workDir));
        return pb.start();
    }

    private static void joinQuietly(Thread t, long timeoutMs) {
        try {
            t.join(timeoutMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static final class BoundedDrain implements Runnable {
        private final InputStream in;
        private final int maxBytes;
        private final ByteArrayOutputStream captured;
        volatile boolean truncated;

        BoundedDrain(InputStream in, int maxBytes) {
            this.in = in;
            this.maxBytes = maxBytes;
            this.captured = new ByteArrayOutputStream(Math.min(4096, maxBytes));
        }

        @Override
        public void run() {
            byte[] buf = new byte[4096];
            try (InputStream stream = in) {
                int n;
                while ((n = stream.read(buf)) != -1) {
                    int remaining = maxBytes - captured.size();
                    if (remaining > 0) {
                        int toKeep = Math.min(remaining, n);
                        captured.write(buf, 0, toKeep);
                        if (toKeep < n) {
                            truncated = true;
                        }
                    } else {
                        truncated = true;
                    }
                }
            } catch (IOException ignored) {
            }
        }

        String asUtf8() {
            return captured.toString(StandardCharsets.UTF_8);
        }
    }
}
