package dev.fugu.companion.fabric.update;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Writer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/**
 * デタッチされる更新ヘルパー JVM（JDK のみ依存）。
 * 起動: {@code java -cp <FuguCompanion JAR> dev.fugu.companion.fabric.update.CompanionUpdateHelper <job.properties>}
 *
 * <p>認証情報を含む起動情報は stdin からメモリ保持のみし、ログ・state・job・例外メッセージへ出さない。
 * 例外はクラス名＋フェーズ程度だけをログする。</p>
 *
 * <p>残余リスク（B-P3-8）: 信頼境界は同一 OS ユーザーである。job.properties /
 * sessions 配下ロックファイルの配置や stdin への REJOIN 送信は、そのユーザー権限で
 * 書き込める主体であれば理論上なりすませるため完全には防げない（同ユーザー前提の
 * ローカル保護が限界）。そのため本ヘルパーは URL/SHA/サイズ・絶対パス・引数上限の
 * 二重検証、フェイルクローズなセッションロック判定、秘密非出力で影響を限定する。
 * 親 PID は開始時刻も照合するが、確認後の PID 再利用レースは残る。</p>
 */
public final class CompanionUpdateHelper {
    public static final int EXIT_OK = 0;
    public static final int EXIT_ERROR = 1;
    public static final int EXIT_LOCK_BUSY = 4;
    public static final long PARENT_POLL_MS = 200L;
    public static final long PARENT_START_TOLERANCE_MS = 5000L;
    public static final long DEFAULT_STDIN_AWAIT_MS = 2000L;
    public static final long DEFAULT_LOCK_WAIT_MS = 120_000L;
    public static final long DEFAULT_LOCK_RETRY_MS = 250L;

    @FunctionalInterface
    public interface ParentProbe {
        boolean isSameParentAlive();
    }

    @FunctionalInterface
    public interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    @FunctionalInterface
    public interface ProcessStarter {
        void start(List<String> command, Path workingDir) throws IOException;
    }

    private final PatchDownloader.Fetcher fetcher;
    private final Function<UpdateJob, ParentProbe> parentProbeFactory;
    private final SessionLocks.AliveChecker sessionAliveChecker;
    private final ProcessStarter processStarter;
    private final LongSupplier clockMillis;
    private final Sleeper sleeper;
    private final long stdinAwaitMs;
    private final Clock applierClock;
    private final Supplier<List<String>> fallbackCommandSupplier;
    private final long lockWaitTimeoutMs;
    private final long lockRetryIntervalMs;

    public CompanionUpdateHelper() {
        this(PatchDownloader.httpFetcher(),
                job -> processHandleProbe(job.parentPid(), job.parentStartEpochMs()),
                SessionLocks.processHandleChecker(),
                defaultProcessStarter(),
                System::currentTimeMillis,
                Thread::sleep,
                DEFAULT_STDIN_AWAIT_MS,
                Clock.systemDefaultZone(),
                LauncherFallback::fallbackCommand,
                DEFAULT_LOCK_WAIT_MS,
                DEFAULT_LOCK_RETRY_MS);
    }

    public CompanionUpdateHelper(
            PatchDownloader.Fetcher fetcher,
            Function<UpdateJob, ParentProbe> parentProbeFactory,
            SessionLocks.AliveChecker sessionAliveChecker,
            ProcessStarter processStarter,
            LongSupplier clockMillis,
            Sleeper sleeper,
            long stdinAwaitMs,
            Clock applierClock,
            Supplier<List<String>> fallbackCommandSupplier) {
        this(fetcher, parentProbeFactory, sessionAliveChecker, processStarter, clockMillis, sleeper,
                stdinAwaitMs, applierClock, fallbackCommandSupplier,
                DEFAULT_LOCK_WAIT_MS, DEFAULT_LOCK_RETRY_MS);
    }

    public CompanionUpdateHelper(
            PatchDownloader.Fetcher fetcher,
            Function<UpdateJob, ParentProbe> parentProbeFactory,
            SessionLocks.AliveChecker sessionAliveChecker,
            ProcessStarter processStarter,
            LongSupplier clockMillis,
            Sleeper sleeper,
            long stdinAwaitMs,
            Clock applierClock,
            Supplier<List<String>> fallbackCommandSupplier,
            long lockWaitTimeoutMs,
            long lockRetryIntervalMs) {
        this.fetcher = fetcher;
        this.parentProbeFactory = parentProbeFactory;
        this.sessionAliveChecker = sessionAliveChecker;
        this.processStarter = processStarter;
        this.clockMillis = clockMillis;
        this.sleeper = sleeper;
        this.stdinAwaitMs = stdinAwaitMs;
        this.applierClock = applierClock;
        this.fallbackCommandSupplier = fallbackCommandSupplier;
        this.lockWaitTimeoutMs = lockWaitTimeoutMs;
        this.lockRetryIntervalMs = Math.max(1L, lockRetryIntervalMs);
    }

    public static void main(String[] args) {
        if (args == null || args.length != 1) {
            System.err.println("CompanionUpdateHelper error class=IllegalArgumentException");
            System.exit(EXIT_ERROR);
            return;
        }
        int code = new CompanionUpdateHelper().run(Path.of(args[0]), System.in);
        System.exit(code);
    }

    public int run(Path jobPath) {
        return run(jobPath, System.in);
    }

    public int run(Path jobPath, InputStream stdin) {
        InputStream effectiveStdin = stdin == null ? new ByteArrayInputStream(new byte[0]) : stdin;
        UpdateJob job;
        try {
            job = UpdateJob.load(jobPath);
        } catch (Throwable loadFailure) {
            return handleInvalidJob(jobPath, loadFailure);
        }

        String phase = "downloading";
        long downloadedState = 0L;
        long totalState = job.totalBytes();
        HelperLogger logger = null;
        FileChannel lockChannel = null;
        FileLock lock = null;
        UpdateState.Writer stateWriter = null;
        StdinReader stdinReader = null;
        try {
            Files.createDirectories(job.updateDir());
            logger = HelperLogger.open(job.logFile(), clockMillis);
            logger.log("start version=" + sanitizeOneLine(job.version()));

            Path lockPath = job.updateDir().resolve("helper.lock");
            lockChannel = FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            lock = acquireHelperLock(lockChannel, logger);
            if (lock == null) {
                logger.log("lock busy");
                return EXIT_LOCK_BUSY;
            }

            stateWriter = new UpdateState.Writer(job.stateFile(), job.version(), clockMillis);
            stateWriter.write("downloading", 0L, totalState, "downloading");
            stdinReader = new StdinReader(effectiveStdin);

            PatchDownloader downloader = new PatchDownloader(fetcher);
            Path filesDir = job.updateDir().resolve("files");
            long completed = 0L;
            for (UpdateJob.Patch patch : job.patches()) {
                long base = completed;
                UpdateState.Writer writer = stateWriter;
                downloader.ensureDownloaded(patch, filesDir, fileBytes -> {
                    try {
                        writer.write("downloading", base + fileBytes, totalState, "downloading");
                    } catch (Exception ignored) {
                        // progress writes are best-effort; final ready state is authoritative
                    }
                });
                completed += patch.sizeBytes();
                downloadedState = completed;
                stateWriter.write("downloading", completed, totalState, "downloading");
            }

            phase = "ready";
            downloadedState = totalState;
            stateWriter.write("ready", totalState, totalState, "ready");
            logger.log("ready");

            ParentProbe probe = parentProbeFactory == null ? null : parentProbeFactory.apply(job);
            if (probe != null) {
                while (probe.isSameParentAlive()) {
                    sleeper.sleep(PARENT_POLL_MS);
                }
            }
            if (stdinReader != null) {
                stdinReader.awaitDone(stdinAwaitMs);
            }

            if (SessionLocks.hasOtherLiveSession(job.updateDir(), job.parentPid(), job.gameDir(),
                    sessionAliveChecker)) {
                phase = "ready";
                stateWriter.write("ready", totalState, totalState, "deferred_by_other_session");
                logger.log("deferred_by_other_session");
                return EXIT_OK;
            }

            phase = "applying";
            stateWriter.write("applying", totalState, totalState, "applying");
            new PatchApplier(applierClock).apply(job.patches(), job.modsDir(), filesDir);

            phase = "applied";
            stateWriter.write("applied", totalState, totalState, "applied");
            logger.log("applied");

            RejoinProtocol.ReadResult rejoinResult = stdinReader == null
                    ? RejoinProtocol.ReadResult.absent() : stdinReader.result();
            if (rejoinResult.isAbsent()) {
                return EXIT_OK;
            }
            if (rejoinResult.isInvalid()) {
                // REJOIN は来たが不正/不完全: 直接再起動せずフォールバックへ進む（値をログしない）
                phase = "fallback_launcher";
                logger.log("rejoin_invalid");
                return fallbackToLauncher(job, stateWriter, logger, totalState,
                        rejoinResult.fallbackServer(), rejoinResult.fallbackServerName());
            }
            RejoinProtocol.RejoinRequest request = rejoinResult.request().orElseThrow();
            phase = "launching";
            boolean launched = false;
            Throwable launchFailure = null;
            try {
                List<String> command = LaunchCommandBuilder.build(request);
                processStarter.start(command, Path.of(request.workingDir()));
                launched = true;
            } catch (Throwable failure) {
                launchFailure = failure;
            }
            if (launched) {
                // 起動成功後の state 書込み失敗をフォールバック起動（二重起動）に繋げない
                try {
                    stateWriter.write("launching", totalState, totalState, "launching");
                } catch (Throwable stateFailure) {
                    logger.log("state_failed phase=launching class="
                            + stateFailure.getClass().getSimpleName());
                }
                logger.log("launching");
                return EXIT_OK;
            }
            logger.log("direct_launch_failed class=" + launchFailure.getClass().getSimpleName());
            phase = "fallback_launcher";
            return fallbackToLauncher(job, stateWriter, logger, totalState,
                    Optional.of(request.server()), Optional.of(request.serverName()));
        } catch (Throwable failure) {
            if (failure instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            String className = failure.getClass().getSimpleName();
            if (logger != null) {
                logger.log("error phase=" + phase + " class=" + className);
            } else {
                System.err.println("CompanionUpdateHelper error phase=" + phase + " class=" + className);
            }
            if (stateWriter != null) {
                try {
                    stateWriter.write("error", downloadedState, totalState, errorMessageFor(phase));
                } catch (Throwable ignored) {
                    // best effort
                }
            }
            return EXIT_ERROR;
        } finally {
            if (lock != null) {
                try {
                    lock.release();
                } catch (Throwable ignored) {
                    // best effort
                }
            }
            if (lockChannel != null) {
                try {
                    lockChannel.close();
                } catch (Throwable ignored) {
                    // best effort
                }
            }
            if (logger != null) {
                logger.closeQuietly();
            }
        }
    }

    /**
     * helper.lock を最大 {@code lockWaitTimeoutMs}（既定120秒）までリトライ取得する。
     * 旧セッションのヘルパーが deferred 終了してロックを解放するのを待つためのもので、
     * 待機中は state を上書きしない（state 書き込み開始前に行う）。タイムアウト時は null。
     */
    private FileLock acquireHelperLock(FileChannel channel, HelperLogger logger)
            throws InterruptedException, IOException {
        long deadlineNanos = System.nanoTime()
                + TimeUnit.MILLISECONDS.toNanos(Math.max(0L, lockWaitTimeoutMs));
        boolean waitedLog = false;
        while (true) {
            FileLock acquired;
            try {
                acquired = channel.tryLock();
            } catch (OverlappingFileLockException overlapped) {
                acquired = null;
            }
            if (acquired != null) {
                return acquired;
            }
            long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
            if (lockWaitTimeoutMs <= 0 || remainingMs <= 0) {
                return null;
            }
            if (!waitedLog) {
                logger.log("waiting for helper lock");
                waitedLog = true;
            }
            sleeper.sleep(Math.min(lockRetryIntervalMs, remainingMs));
        }
    }

    /**
     * 公式ランチャーフォールバック。server が使える場合のみ autojoin マーカーを書き、
     * 使えない場合はマーカーを省略して公式ランチャー起動のみ行う。
     * autojoin 書込みとランチャー起動の両方が失敗したら phase=error / exit 1。
     */
    private int fallbackToLauncher(UpdateJob job, UpdateState.Writer stateWriter, HelperLogger logger,
            long totalState, Optional<String> server, Optional<String> serverName) {
        boolean autoJoinOk = false;
        if (server.isPresent()) {
            try {
                LauncherFallback.writeAutoJoin(job.gameDir(), server.get(),
                        serverName.orElse(server.get()), clockMillis.getAsLong());
                autoJoinOk = true;
            } catch (Throwable autoJoinFailure) {
                logger.log("autojoin_failed class=" + autoJoinFailure.getClass().getSimpleName());
            }
        } else {
            logger.log("autojoin_skipped_invalid_server");
        }
        boolean fallbackOk = false;
        try {
            processStarter.start(fallbackCommandSupplier.get(), null);
            fallbackOk = true;
        } catch (Throwable fallbackFailure) {
            logger.log("fallback_launch_failed class=" + fallbackFailure.getClass().getSimpleName());
        }
        if (!autoJoinOk && !fallbackOk) {
            logger.log("error phase=fallback_launcher class=FallbackFailed");
            try {
                stateWriter.write("error", totalState, totalState, "fallback_failed");
            } catch (Throwable stateFailure) {
                logger.log("state_failed phase=error class=" + stateFailure.getClass().getSimpleName());
            }
            return EXIT_ERROR;
        }
        try {
            stateWriter.write("fallback_launcher", totalState, totalState, "fallback_launcher");
        } catch (Throwable stateFailure) {
            logger.log("state_failed class=" + stateFailure.getClass().getSimpleName());
        }
        logger.log("fallback_launcher");
        return EXIT_OK;
    }

    private static String errorMessageFor(String phase) {
        return switch (phase) {
            case "downloading" -> "download_failed";
            case "applying" -> "apply_failed";
            case "launching" -> "launch_failed";
            case "fallback_launcher" -> "fallback_failed";
            default -> "error";
        };
    }

    private int handleInvalidJob(Path jobPath, Throwable loadFailure) {
        String className = loadFailure.getClass().getSimpleName();
        System.err.println("CompanionUpdateHelper error phase=init class=" + className);
        try {
            Properties raw = PropertiesFiles.load(jobPath);
            String logFile = trimOrEmpty(raw.getProperty("logFile"));
            String stateFile = trimOrEmpty(raw.getProperty("stateFile"));
            String version = trimOrEmpty(raw.getProperty("version"));
            if (!logFile.isBlank()) {
                HelperLogger logger = HelperLogger.open(Path.of(logFile), clockMillis);
                try {
                    logger.log("error phase=init class=" + className);
                } finally {
                    logger.closeQuietly();
                }
            }
            if (!stateFile.isBlank()) {
                UpdateState.Writer writer = new UpdateState.Writer(Path.of(stateFile), version, clockMillis);
                writer.write("error", 0L, 0L, "invalid_job");
            }
        } catch (Throwable ignored) {
            // job itself is unreadable; stderr line above is the only output
        }
        return EXIT_ERROR;
    }

    private static String trimOrEmpty(String value) {
        return value == null ? "" : value.trim();
    }

    private static String sanitizeOneLine(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < value.length() && out.length() < 200; i++) {
            char c = value.charAt(i);
            out.append(Character.isISOControl(c) ? ' ' : c);
        }
        return out.toString().trim();
    }

    /** ProcessHandle ベースの親判定。開始時刻が取れない場合は PID のみで判定する。 */
    public static ParentProbe processHandleProbe(long pid, long expectedStartEpochMs) {
        return () -> {
            Optional<ProcessHandle> handle = ProcessHandle.of(pid);
            if (handle.isEmpty() || !handle.get().isAlive()) {
                return false;
            }
            if (expectedStartEpochMs <= 0) {
                return true;
            }
            Optional<Instant> start = handle.get().info().startInstant();
            if (start.isEmpty()) {
                return true;
            }
            long actual = start.get().toEpochMilli();
            return Math.abs(actual - expectedStartEpochMs) <= PARENT_START_TOLERANCE_MS;
        };
    }

    public static ProcessStarter defaultProcessStarter() {
        return (command, workingDir) -> {
            ProcessBuilder builder = new ProcessBuilder(command);
            if (workingDir != null) {
                builder.directory(workingDir.toFile());
            }
            builder.redirectOutput(ProcessBuilder.Redirect.DISCARD);
            builder.redirectError(ProcessBuilder.Redirect.DISCARD);
            builder.start();
        };
    }

    /** stdin をデーモンスレッドで読み、REJOIN をメモリ保持する。親終了で EOF になっても main は継続する。 */
    static final class StdinReader {
        private final AtomicReference<RejoinProtocol.ReadResult> result =
                new AtomicReference<>(RejoinProtocol.ReadResult.absent());
        private final CountDownLatch done = new CountDownLatch(1);
        private final Thread thread;

        StdinReader(InputStream input) {
            this.thread = new Thread(() -> {
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(input, StandardCharsets.UTF_8))) {
                    result.set(RejoinProtocol.readBlock(reader));
                } catch (Throwable ignored) {
                    result.set(RejoinProtocol.ReadResult.absent());
                } finally {
                    done.countDown();
                }
            });
            thread.setDaemon(true);
            thread.setName("companion-update-stdin");
            thread.start();
        }

        boolean awaitDone(long timeoutMs) {
            try {
                return done.await(timeoutMs, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return done.getCount() == 0;
            }
        }

        RejoinProtocol.ReadResult result() {
            return result.get();
        }

        Thread thread() {
            return thread;
        }
    }

    static final class HelperLogger implements Closeable {
        private final Writer writer;
        private final LongSupplier clockMillis;

        private HelperLogger(Writer writer, LongSupplier clockMillis) {
            this.writer = writer;
            this.clockMillis = clockMillis;
        }

        static HelperLogger open(Path logFile, LongSupplier clockMillis) {
            Writer writer = null;
            try {
                Path parent = logFile.toAbsolutePath().getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                writer = Files.newBufferedWriter(logFile, StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND, StandardOpenOption.WRITE);
            } catch (Throwable ignored) {
                writer = null;
            }
            return new HelperLogger(writer, clockMillis);
        }

        synchronized void log(String message) {
            if (writer == null) {
                return;
            }
            try {
                writer.write(clockMillis.getAsLong() + " " + sanitizeOneLine(message));
                writer.write('\n');
                writer.flush();
            } catch (Throwable ignored) {
                // logging is best effort and never throws secrets-bearing exceptions upward
            }
        }

        void closeQuietly() {
            close();
        }

        @Override
        public synchronized void close() {
            if (writer != null) {
                try {
                    writer.close();
                } catch (Throwable ignored) {
                    // best effort
                }
            }
        }
    }
}
