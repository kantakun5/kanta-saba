package dev.fugu.media.gateway;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import dev.fugu.contracts.blocks.CustomBlockContract;
import dev.fugu.contracts.media.MediaGrant;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;

/**
 * External MediaGateway (S9). Paper never hosts this; binaries stay out of plugin channels.
 * Discord posting uses webhook from the gateway process only (no BotToken on Paper).
 */
public final class MediaGatewayMain {
    public static final int CONTROL_THREADS = 8;
    public static final int CONTROL_QUEUE_CAPACITY = 128;
    public static final int STREAM_THREADS = 24;
    public static final int STREAM_QUEUE_CAPACITY = 64;
    public static final int JUKEBOX_STREAM_THREADS = 24;
    public static final int JUKEBOX_STREAM_QUEUE_CAPACITY = 64;
    public static final long DEFAULT_JUKEBOX_STREAM_DEADLINE_MS =
            JukeboxMediaHandler.DEFAULT_REQUEST_DEADLINE_MS;
    public static final long DEFAULT_PACK_STREAM_DEADLINE_MS = 60_000L;
    public static final int PACK_RATE_MAX_PER_WINDOW = 10;
    public static final long PACK_RATE_WINDOW_MS = 10_000L;
    public static final int PACK_MAX_ACTIVE_PER_CLIENT = 2;
    public static final int PACK_MAX_ACTIVE_GLOBAL = 8;
    // Missing-pack probes have their own per-client budget, separate from the stream
    // budget above: a flood of bogus names is capped with 429 before any channel open,
    // and only misses consume this budget, so valid packs keep their stream allowance.
    public static final int PACK_PROBE_MAX_PER_WINDOW = 120;
    public static final long PACK_PROBE_RATE_WINDOW_MS = 10_000L;
    // Global read cap (64) plus headroom: with only 64 pool threads the 65th read would sit in
    // the ArrayBlockingQueue instead of reaching BlockTextureHandler.tryAcquireReadSlot; the
    // +8 spare threads let it fail fast with 429 READ_CONCURRENCY_LIMIT while 64 reads run.
    // ThreadPoolExecutor creates threads on demand, so this costs nothing at startup.
    public static final int BLOCK_TEXTURE_THREADS =
            CustomBlockContract.GATEWAY_MAX_CONCURRENT_READS_GLOBAL + 8;
    public static final int BLOCK_TEXTURE_QUEUE_CAPACITY = 64;
    public static final long DEFAULT_BLOCK_TEXTURE_DEADLINE_MS = 30_000L;

    public record ServerConfig(
            int port,
            String secret,
            String deploymentId,
            long ttlSeconds,
            long assetTtlSeconds,
            int maxBytes,
            long maxTotalBytes,
            long maxSubjectBytes,
            boolean allowAnonymousToken,
            Path packRoot,
            Path assetRoot,
            Path jukeboxRoot,
            String webhookUrl,
            boolean production,
            int controlThreads,
            int controlQueueCapacity,
            int streamThreads,
            int streamQueueCapacity,
            int jukeboxStreamThreads,
            int jukeboxStreamQueueCapacity,
            long jukeboxStreamDeadlineMs,
            Path emojiFixtureDir,
            Path blocksRoot,
            int jukeboxPort,
            boolean allowLegacySharedJukeboxForTestOnly,
            long voiceAssetTtlSeconds) {
        public ServerConfig {
            // B-261: an unset/invalid voice TTL falls back to the 7-day default instead of
            // failing construction (the CLI layer additionally warns on bad input). Values
            // above the 366-day cap likewise fall back so now+ttl can never overflow.
            if (voiceAssetTtlSeconds < 1L
                    || voiceAssetTtlSeconds > AssetStore.MAX_VOICE_ASSET_TTL_SECONDS) {
                voiceAssetTtlSeconds = AssetStore.DEFAULT_VOICE_ASSET_TTL_SECONDS;
            }
            // Program-layer predicates only (B-221 §3.6 layer 2). This layer never reads
            // environment variables; FUGU_REQUIRE_PRODUCTION is enforced by the CLI layer in main.
            if (jukeboxPort < -1
                    || jukeboxPort > 65535
                    || (jukeboxPort > 0 && jukeboxPort == port)) {
                throw new IllegalArgumentException("INVALID_JUKEBOX_PORT");
            }
            if (allowLegacySharedJukeboxForTestOnly && production) {
                throw new IllegalArgumentException("LEGACY_JUKEBOX_FORBIDDEN_IN_PRODUCTION");
            }
            if (allowLegacySharedJukeboxForTestOnly && jukeboxPort >= 0) {
                throw new IllegalArgumentException("LEGACY_AND_SPLIT_CONFLICT");
            }
            if (jukeboxPort >= 0 && jukeboxRoot == null) {
                throw new IllegalArgumentException("JUKEBOX_ROOT_REQUIRED");
            }
            if (allowLegacySharedJukeboxForTestOnly && jukeboxRoot == null) {
                throw new IllegalArgumentException("LEGACY_JUKEBOX_ROOT_REQUIRED");
            }
            if (jukeboxPort == -1
                    && jukeboxRoot != null
                    && !allowLegacySharedJukeboxForTestOnly) {
                throw new IllegalArgumentException("JUKEBOX_SPLIT_PORT_REQUIRED");
            }
            if (jukeboxStreamDeadlineMs <= 0L) {
                throw new IllegalArgumentException("jukeboxStreamDeadlineMs must be positive");
            }
        }

        /** Previous canonical signature (26 args, no voice TTL); kept for source compatibility. */
        public ServerConfig(
                int port,
                String secret,
                String deploymentId,
                long ttlSeconds,
                long assetTtlSeconds,
                int maxBytes,
                long maxTotalBytes,
                long maxSubjectBytes,
                boolean allowAnonymousToken,
                Path packRoot,
                Path assetRoot,
                Path jukeboxRoot,
                String webhookUrl,
                boolean production,
                int controlThreads,
                int controlQueueCapacity,
                int streamThreads,
                int streamQueueCapacity,
                int jukeboxStreamThreads,
                int jukeboxStreamQueueCapacity,
                long jukeboxStreamDeadlineMs,
                Path emojiFixtureDir,
                Path blocksRoot,
                int jukeboxPort,
                boolean allowLegacySharedJukeboxForTestOnly) {
            this(
                    port,
                    secret,
                    deploymentId,
                    ttlSeconds,
                    assetTtlSeconds,
                    maxBytes,
                    maxTotalBytes,
                    maxSubjectBytes,
                    allowAnonymousToken,
                    packRoot,
                    assetRoot,
                    jukeboxRoot,
                    webhookUrl,
                    production,
                    controlThreads,
                    controlQueueCapacity,
                    streamThreads,
                    streamQueueCapacity,
                    jukeboxStreamThreads,
                    jukeboxStreamQueueCapacity,
                    jukeboxStreamDeadlineMs,
                    emojiFixtureDir,
                    blocksRoot,
                    jukeboxPort,
                    allowLegacySharedJukeboxForTestOnly,
                    AssetStore.DEFAULT_VOICE_ASSET_TTL_SECONDS);
        }

        /** Previous canonical signature (22 args, no blocksRoot); kept for source compatibility. */
        public ServerConfig(
                int port,
                String secret,
                String deploymentId,
                long ttlSeconds,
                long assetTtlSeconds,
                int maxBytes,
                long maxTotalBytes,
                long maxSubjectBytes,
                boolean allowAnonymousToken,
                Path packRoot,
                Path assetRoot,
                Path jukeboxRoot,
                String webhookUrl,
                boolean production,
                int controlThreads,
                int controlQueueCapacity,
                int streamThreads,
                int streamQueueCapacity,
                int jukeboxStreamThreads,
                int jukeboxStreamQueueCapacity,
                long jukeboxStreamDeadlineMs,
                Path emojiFixtureDir) {
            this(
                    port,
                    secret,
                    deploymentId,
                    ttlSeconds,
                    assetTtlSeconds,
                    maxBytes,
                    maxTotalBytes,
                    maxSubjectBytes,
                    allowAnonymousToken,
                    packRoot,
                    assetRoot,
                    jukeboxRoot,
                    webhookUrl,
                    production,
                    controlThreads,
                    controlQueueCapacity,
                    streamThreads,
                    streamQueueCapacity,
                    jukeboxStreamThreads,
                    jukeboxStreamQueueCapacity,
                    jukeboxStreamDeadlineMs,
                    emojiFixtureDir,
                    null,
                    -1,
                    false);
        }

        /** Previous canonical signature (23 args, with blocksRoot); kept for source compatibility. */
        public ServerConfig(
                int port,
                String secret,
                String deploymentId,
                long ttlSeconds,
                long assetTtlSeconds,
                int maxBytes,
                long maxTotalBytes,
                long maxSubjectBytes,
                boolean allowAnonymousToken,
                Path packRoot,
                Path assetRoot,
                Path jukeboxRoot,
                String webhookUrl,
                boolean production,
                int controlThreads,
                int controlQueueCapacity,
                int streamThreads,
                int streamQueueCapacity,
                int jukeboxStreamThreads,
                int jukeboxStreamQueueCapacity,
                long jukeboxStreamDeadlineMs,
                Path emojiFixtureDir,
                Path blocksRoot) {
            this(
                    port,
                    secret,
                    deploymentId,
                    ttlSeconds,
                    assetTtlSeconds,
                    maxBytes,
                    maxTotalBytes,
                    maxSubjectBytes,
                    allowAnonymousToken,
                    packRoot,
                    assetRoot,
                    jukeboxRoot,
                    webhookUrl,
                    production,
                    controlThreads,
                    controlQueueCapacity,
                    streamThreads,
                    streamQueueCapacity,
                    jukeboxStreamThreads,
                    jukeboxStreamQueueCapacity,
                    jukeboxStreamDeadlineMs,
                    emojiFixtureDir,
                    blocksRoot,
                    -1,
                    false);
        }

        public ServerConfig(
                int port,
                String secret,
                String deploymentId,
                long ttlSeconds,
                long assetTtlSeconds,
                int maxBytes,
                long maxTotalBytes,
                long maxSubjectBytes,
                boolean allowAnonymousToken,
                Path packRoot,
                Path assetRoot,
                Path jukeboxRoot,
                String webhookUrl,
                boolean production,
                int controlThreads,
                int controlQueueCapacity,
                int streamThreads,
                int streamQueueCapacity,
                int jukeboxStreamThreads,
                int jukeboxStreamQueueCapacity,
                long jukeboxStreamDeadlineMs) {
            this(
                    port,
                    secret,
                    deploymentId,
                    ttlSeconds,
                    assetTtlSeconds,
                    maxBytes,
                    maxTotalBytes,
                    maxSubjectBytes,
                    allowAnonymousToken,
                    packRoot,
                    assetRoot,
                    jukeboxRoot,
                    webhookUrl,
                    production,
                    controlThreads,
                    controlQueueCapacity,
                    streamThreads,
                    streamQueueCapacity,
                    jukeboxStreamThreads,
                    jukeboxStreamQueueCapacity,
                    jukeboxStreamDeadlineMs,
                    null);
        }

        public ServerConfig(
                int port,
                String secret,
                String deploymentId,
                long ttlSeconds,
                long assetTtlSeconds,
                int maxBytes,
                long maxTotalBytes,
                long maxSubjectBytes,
                boolean allowAnonymousToken,
                Path packRoot,
                Path assetRoot,
                Path jukeboxRoot,
                String webhookUrl,
                boolean production,
                int controlThreads,
                int controlQueueCapacity,
                int streamThreads,
                int streamQueueCapacity) {
            this(
                    port,
                    secret,
                    deploymentId,
                    ttlSeconds,
                    assetTtlSeconds,
                    maxBytes,
                    maxTotalBytes,
                    maxSubjectBytes,
                    allowAnonymousToken,
                    packRoot,
                    assetRoot,
                    jukeboxRoot,
                    webhookUrl,
                    production,
                    controlThreads,
                    controlQueueCapacity,
                    streamThreads,
                    streamQueueCapacity,
                    JUKEBOX_STREAM_THREADS,
                    JUKEBOX_STREAM_QUEUE_CAPACITY,
                    DEFAULT_JUKEBOX_STREAM_DEADLINE_MS,
                    null);
        }

        public static ServerConfig defaults(
                int port,
                String secret,
                String deploymentId,
                Path assetRoot,
                Path packRoot,
                Path jukeboxRoot) {
            return new ServerConfig(
                    port,
                    secret,
                    deploymentId,
                    120L,
                    3600L,
                    InspectService.DEFAULT_MAX_BYTES,
                    256L * 1024L * 1024L,
                    32L * 1024L * 1024L,
                    false,
                    packRoot,
                    assetRoot,
                    jukeboxRoot,
                    null,
                    false,
                    CONTROL_THREADS,
                    CONTROL_QUEUE_CAPACITY,
                    STREAM_THREADS,
                    STREAM_QUEUE_CAPACITY,
                    JUKEBOX_STREAM_THREADS,
                    JUKEBOX_STREAM_QUEUE_CAPACITY,
                    DEFAULT_JUKEBOX_STREAM_DEADLINE_MS,
                    null,
                    assetRoot == null ? null : assetRoot.resolve("blocks"),
                    -1,
                    false);
        }

        public ServerConfig withPoolSizes(
                int controlThreads,
                int controlQueueCapacity,
                int streamThreads,
                int streamQueueCapacity) {
            return new ServerConfig(
                    port,
                    secret,
                    deploymentId,
                    ttlSeconds,
                    assetTtlSeconds,
                    maxBytes,
                    maxTotalBytes,
                    maxSubjectBytes,
                    allowAnonymousToken,
                    packRoot,
                    assetRoot,
                    jukeboxRoot,
                    webhookUrl,
                    production,
                    controlThreads,
                    controlQueueCapacity,
                    streamThreads,
                    streamQueueCapacity,
                    streamThreads,
                    streamQueueCapacity,
                    jukeboxStreamDeadlineMs,
                    emojiFixtureDir,
                    blocksRoot,
                    jukeboxPort,
                    allowLegacySharedJukeboxForTestOnly,
                    voiceAssetTtlSeconds);
        }

        public ServerConfig withJukeboxPoolSizes(
                int jukeboxStreamThreads, int jukeboxStreamQueueCapacity) {
            return new ServerConfig(
                    port,
                    secret,
                    deploymentId,
                    ttlSeconds,
                    assetTtlSeconds,
                    maxBytes,
                    maxTotalBytes,
                    maxSubjectBytes,
                    allowAnonymousToken,
                    packRoot,
                    assetRoot,
                    jukeboxRoot,
                    webhookUrl,
                    production,
                    controlThreads,
                    controlQueueCapacity,
                    streamThreads,
                    streamQueueCapacity,
                    jukeboxStreamThreads,
                    jukeboxStreamQueueCapacity,
                    jukeboxStreamDeadlineMs,
                    emojiFixtureDir,
                    blocksRoot,
                    jukeboxPort,
                    allowLegacySharedJukeboxForTestOnly,
                    voiceAssetTtlSeconds);
        }

        public ServerConfig withJukeboxStreamDeadlineMs(long jukeboxStreamDeadlineMs) {
            return new ServerConfig(
                    port,
                    secret,
                    deploymentId,
                    ttlSeconds,
                    assetTtlSeconds,
                    maxBytes,
                    maxTotalBytes,
                    maxSubjectBytes,
                    allowAnonymousToken,
                    packRoot,
                    assetRoot,
                    jukeboxRoot,
                    webhookUrl,
                    production,
                    controlThreads,
                    controlQueueCapacity,
                    streamThreads,
                    streamQueueCapacity,
                    jukeboxStreamThreads,
                    jukeboxStreamQueueCapacity,
                    jukeboxStreamDeadlineMs,
                    emojiFixtureDir,
                    blocksRoot,
                    jukeboxPort,
                    allowLegacySharedJukeboxForTestOnly,
                    voiceAssetTtlSeconds);
        }

        public ServerConfig withEmojiFixtureDir(Path emojiFixtureDir) {
            return new ServerConfig(
                    port,
                    secret,
                    deploymentId,
                    ttlSeconds,
                    assetTtlSeconds,
                    maxBytes,
                    maxTotalBytes,
                    maxSubjectBytes,
                    allowAnonymousToken,
                    packRoot,
                    assetRoot,
                    jukeboxRoot,
                    webhookUrl,
                    production,
                    controlThreads,
                    controlQueueCapacity,
                    streamThreads,
                    streamQueueCapacity,
                    jukeboxStreamThreads,
                    jukeboxStreamQueueCapacity,
                    jukeboxStreamDeadlineMs,
                    emojiFixtureDir,
                    blocksRoot,
                    jukeboxPort,
                    allowLegacySharedJukeboxForTestOnly,
                    voiceAssetTtlSeconds);
        }

        public ServerConfig withBlocksRoot(Path blocksRoot) {
            return new ServerConfig(
                    port,
                    secret,
                    deploymentId,
                    ttlSeconds,
                    assetTtlSeconds,
                    maxBytes,
                    maxTotalBytes,
                    maxSubjectBytes,
                    allowAnonymousToken,
                    packRoot,
                    assetRoot,
                    jukeboxRoot,
                    webhookUrl,
                    production,
                    controlThreads,
                    controlQueueCapacity,
                    streamThreads,
                    streamQueueCapacity,
                    jukeboxStreamThreads,
                    jukeboxStreamQueueCapacity,
                    jukeboxStreamDeadlineMs,
                    emojiFixtureDir,
                    blocksRoot,
                    jukeboxPort,
                    allowLegacySharedJukeboxForTestOnly,
                    voiceAssetTtlSeconds);
        }

        /**
         * Atomically enables the split dedicated Jukebox listener (product API, B-221 §3.6).
         * The legacy test-only flag is cleared so root/port never pass through an invalid
         * intermediate state. {@code jukeboxPort} may be {@code 0} for an ephemeral test port.
         */
        public ServerConfig withSplitJukebox(Path jukeboxRoot, int jukeboxPort) {
            return new ServerConfig(
                    port,
                    secret,
                    deploymentId,
                    ttlSeconds,
                    assetTtlSeconds,
                    maxBytes,
                    maxTotalBytes,
                    maxSubjectBytes,
                    allowAnonymousToken,
                    packRoot,
                    assetRoot,
                    jukeboxRoot,
                    webhookUrl,
                    production,
                    controlThreads,
                    controlQueueCapacity,
                    streamThreads,
                    streamQueueCapacity,
                    jukeboxStreamThreads,
                    jukeboxStreamQueueCapacity,
                    jukeboxStreamDeadlineMs,
                    emojiFixtureDir,
                    blocksRoot,
                    jukeboxPort,
                    false,
                    voiceAssetTtlSeconds);
        }

        /** Returns a copy with the voice asset TTL changed (B-261); values &lt; 1 fall back to 7 days. */
        public ServerConfig withVoiceAssetTtlSeconds(long voiceAssetTtlSeconds) {
            return new ServerConfig(
                    port,
                    secret,
                    deploymentId,
                    ttlSeconds,
                    assetTtlSeconds,
                    maxBytes,
                    maxTotalBytes,
                    maxSubjectBytes,
                    allowAnonymousToken,
                    packRoot,
                    assetRoot,
                    jukeboxRoot,
                    webhookUrl,
                    production,
                    controlThreads,
                    controlQueueCapacity,
                    streamThreads,
                    streamQueueCapacity,
                    jukeboxStreamThreads,
                    jukeboxStreamQueueCapacity,
                    jukeboxStreamDeadlineMs,
                    emojiFixtureDir,
                    blocksRoot,
                    jukeboxPort,
                    allowLegacySharedJukeboxForTestOnly,
                    voiceAssetTtlSeconds);
        }

        /** Returns a copy with a different Discord webhook URL (B-261 tests / local fixtures). */
        public ServerConfig withWebhookUrl(String webhookUrl) {
            return new ServerConfig(
                    port,
                    secret,
                    deploymentId,
                    ttlSeconds,
                    assetTtlSeconds,
                    maxBytes,
                    maxTotalBytes,
                    maxSubjectBytes,
                    allowAnonymousToken,
                    packRoot,
                    assetRoot,
                    jukeboxRoot,
                    webhookUrl,
                    production,
                    controlThreads,
                    controlQueueCapacity,
                    streamThreads,
                    streamQueueCapacity,
                    jukeboxStreamThreads,
                    jukeboxStreamQueueCapacity,
                    jukeboxStreamDeadlineMs,
                    emojiFixtureDir,
                    blocksRoot,
                    jukeboxPort,
                    allowLegacySharedJukeboxForTestOnly,
                    voiceAssetTtlSeconds);
        }
    }

    /** Fair per-client-IP rate and concurrency admission controller for {@code /packs/} (JB-39). */
    static final class PackAdmission {
        enum Decision {
            ALLOWED,
            RATE_LIMIT,
            CLIENT_BUSY,
            GLOBAL_BUSY
        }

        private final TokenRateGate clientRateGate;
        private final TokenRateGate probeRateGate;
        private final int maxActivePerClient;
        private final int maxActiveGlobal;
        private final Semaphore globalGate;
        private final ConcurrentHashMap<String, AtomicInteger> clientActive =
                new ConcurrentHashMap<>();
        private final LongSupplier nowMillis;
        private volatile Runnable beforeStreamHook;

        PackAdmission() {
            this(
                    PACK_RATE_MAX_PER_WINDOW,
                    PACK_RATE_WINDOW_MS,
                    PACK_MAX_ACTIVE_PER_CLIENT,
                    PACK_MAX_ACTIVE_GLOBAL,
                    System::currentTimeMillis);
        }

        PackAdmission(
                int rateMaxPerWindow,
                long rateWindowMs,
                int maxActivePerClient,
                int maxActiveGlobal,
                LongSupplier nowMillis) {
            this(
                    rateMaxPerWindow,
                    rateWindowMs,
                    maxActivePerClient,
                    maxActiveGlobal,
                    nowMillis,
                    PACK_PROBE_MAX_PER_WINDOW,
                    PACK_PROBE_RATE_WINDOW_MS);
        }

        PackAdmission(
                int rateMaxPerWindow,
                long rateWindowMs,
                int maxActivePerClient,
                int maxActiveGlobal,
                LongSupplier nowMillis,
                int probeMaxPerWindow,
                long probeRateWindowMs) {
            this.clientRateGate = new TokenRateGate(rateMaxPerWindow, rateWindowMs);
            this.probeRateGate = new TokenRateGate(probeMaxPerWindow, probeRateWindowMs);
            this.maxActivePerClient = Math.max(1, maxActivePerClient);
            this.maxActiveGlobal = Math.max(1, maxActiveGlobal);
            this.globalGate = new Semaphore(this.maxActiveGlobal, true);
            this.nowMillis = Objects.requireNonNull(nowMillis, "nowMillis");
        }

        /** Missing-pack probe budget (separate from the stream budget in {@link #tryAcquire}). */
        boolean tryProbe(String clientKey) {
            String key = (clientKey == null || clientKey.isBlank()) ? "unknown" : clientKey;
            return probeRateGate.allow(key, nowMillis.getAsLong());
        }

        Decision tryAcquire(String clientKey) {
            String key = (clientKey == null || clientKey.isBlank()) ? "unknown" : clientKey;
            if (!clientRateGate.allow(key, nowMillis.getAsLong())) {
                return Decision.RATE_LIMIT;
            }
            if (!tryAcquireClientSlot(key)) {
                return Decision.CLIENT_BUSY;
            }
            if (!globalGate.tryAcquire()) {
                releaseClientSlot(key);
                return Decision.GLOBAL_BUSY;
            }
            return Decision.ALLOWED;
        }

        void release(String clientKey) {
            String key = (clientKey == null || clientKey.isBlank()) ? "unknown" : clientKey;
            globalGate.release();
            releaseClientSlot(key);
        }

        int activeGlobal() {
            return maxActiveGlobal - globalGate.availablePermits();
        }

        int activeForClient(String clientKey) {
            AtomicInteger c = clientActive.get(clientKey);
            return c == null ? 0 : c.get();
        }

        void setBeforeStreamHook(Runnable hook) {
            this.beforeStreamHook = hook;
        }

        Runnable beforeStreamHook() {
            return beforeStreamHook;
        }

        private boolean tryAcquireClientSlot(String key) {
            boolean[] acquired = {false};
            clientActive.compute(
                    key,
                    (k, current) -> {
                        int count = current == null ? 0 : current.get();
                        if (count >= maxActivePerClient) {
                            return current;
                        }
                        acquired[0] = true;
                        if (current == null) {
                            return new AtomicInteger(1);
                        }
                        current.incrementAndGet();
                        return current;
                    });
            return acquired[0];
        }

        private void releaseClientSlot(String key) {
            clientActive.computeIfPresent(
                    key,
                    (k, current) -> {
                        int remaining = current.decrementAndGet();
                        return remaining <= 0 ? null : current;
                    });
        }
    }

    public static final class RunningServer implements AutoCloseable {
        private final HttpServer server;
        private final ExecutorService dispatchExecutor;
        private final ThreadPoolExecutor controlExecutor;
        private final ThreadPoolExecutor streamExecutor;
        private final ThreadPoolExecutor jukeboxStreamExecutor;
        private final ScheduledExecutorService sweeper;
        private final ScheduledExecutorService deadlineScheduler;
        private final JukeboxMediaHandler jukeboxHandler;
        private final PackAdmission packAdmission;
        private final ThreadPoolExecutor blockTextureExecutor;
        private final BlockTextureHandler blockTextureHandler;
        private final BlockTextureStore blockTextureStore;
        private final HttpServer jukeboxServer;
        private final String jukeboxMode;

        RunningServer(
                HttpServer server,
                ExecutorService dispatchExecutor,
                ThreadPoolExecutor controlExecutor,
                ThreadPoolExecutor streamExecutor,
                ThreadPoolExecutor jukeboxStreamExecutor,
                ScheduledExecutorService sweeper,
                ScheduledExecutorService deadlineScheduler,
                JukeboxMediaHandler jukeboxHandler,
                PackAdmission packAdmission,
                ThreadPoolExecutor blockTextureExecutor,
                BlockTextureHandler blockTextureHandler,
                BlockTextureStore blockTextureStore,
                HttpServer jukeboxServer,
                String jukeboxMode) {
            this.server = server;
            this.dispatchExecutor = dispatchExecutor;
            this.controlExecutor = controlExecutor;
            this.streamExecutor = streamExecutor;
            this.jukeboxStreamExecutor = jukeboxStreamExecutor;
            this.sweeper = sweeper;
            this.deadlineScheduler = deadlineScheduler;
            this.jukeboxHandler = jukeboxHandler;
            this.packAdmission = packAdmission;
            this.blockTextureExecutor = blockTextureExecutor;
            this.blockTextureHandler = blockTextureHandler;
            this.blockTextureStore = blockTextureStore;
            this.jukeboxServer = jukeboxServer;
            this.jukeboxMode = jukeboxMode;
        }

        public int port() {
            return server.getAddress().getPort();
        }

        public String baseUrl() {
            return "http://127.0.0.1:" + port();
        }

        /** B-221 §3.6: disabled=false, split=true. There is no legacy mode in the product. */
        public boolean jukeboxEnabled() {
            return !"disabled".equals(jukeboxMode);
        }

        /** B-221 §3.6: disabled=-1, split=actual dedicated port. */
        public int jukeboxPort() {
            if ("split-loopback".equals(jukeboxMode)) {
                return jukeboxServer == null ? -1 : jukeboxServer.getAddress().getPort();
            }
            return -1;
        }

        /** B-221 §3.6: disabled=null, split=http://127.0.0.1:&lt;jukeboxPort&gt;. */
        public String jukeboxBaseUrl() {
            if ("disabled".equals(jukeboxMode)) {
                return null;
            }
            return "http://127.0.0.1:" + jukeboxPort();
        }

        public String jukeboxMode() {
            return jukeboxMode;
        }

        JukeboxMediaHandler jukeboxHandler() {
            return jukeboxHandler;
        }

        /** Actual dedicated-listener bind address (split only), for loopback verification. */
        InetSocketAddress jukeboxAddress() {
            return jukeboxServer == null ? null : jukeboxServer.getAddress();
        }

        PackAdmission packAdmission() {
            return packAdmission;
        }

        ThreadPoolExecutor controlExecutor() {
            return controlExecutor;
        }

        ThreadPoolExecutor streamExecutor() {
            return streamExecutor;
        }

        ThreadPoolExecutor jukeboxStreamExecutor() {
            return jukeboxStreamExecutor;
        }

        ThreadPoolExecutor blockTextureExecutor() {
            return blockTextureExecutor;
        }

        BlockTextureHandler blockTextureHandler() {
            return blockTextureHandler;
        }

        BlockTextureStore blockTextureStore() {
            return blockTextureStore;
        }

        @Override
        public void close() {
            controlExecutor.shutdownNow();
            streamExecutor.shutdownNow();
            jukeboxStreamExecutor.shutdownNow();
            if (blockTextureExecutor != null) {
                blockTextureExecutor.shutdownNow();
            }
            deadlineScheduler.shutdownNow();
            sweeper.shutdownNow();
            server.stop(0);
            if (jukeboxServer != null) {
                jukeboxServer.stop(0);
            }
            dispatchExecutor.shutdownNow();
        }
    }

    /** Parses {@code --voice-asset-ttl-seconds}; returns {@code null} for missing/invalid/&lt;1 input. */
    static Long tryParseVoiceAssetTtlSeconds(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            long value = Long.parseLong(raw.trim());
            return value < 1L || value > AssetStore.MAX_VOICE_ASSET_TTL_SECONDS ? null : value;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    /** Voice TTL for a raw CLI value, falling back to the 7-day default when invalid. */
    static long parseVoiceAssetTtlSeconds(String raw) {
        Long parsed = tryParseVoiceAssetTtlSeconds(raw);
        return parsed == null ? AssetStore.DEFAULT_VOICE_ASSET_TTL_SECONDS : parsed;
    }

    /** Only the exact value {@code "1"} activates the production requirement (B-221 §3.6). */
    static boolean requireProductionRequested(String envValue) {
        return "1".equals(envValue);
    }

    /**
     * CLI-layer 10-row priority decision table (B-221 §3.6 layer 1). Returns the first matching
     * refusal reason code, or empty when startup may proceed (row 8 disabled / row 9 split).
     * Row 10 (legacy flag with root, no port, non-production) has no product mode: the product
     * CLI rejects it without transitioning to any legacy mode.
     */
    static Optional<String> jukeboxCliRefusal(
            boolean requireProduction,
            boolean production,
            boolean jukeboxPortProvided,
            int jukeboxPort,
            int port,
            boolean jukeboxRootPresent,
            boolean legacyFlagProvided) {
        // Row 1
        if (requireProduction && !production) {
            return Optional.of("PRODUCTION_MODE_REQUIRED");
        }
        // Row 2
        if (production && legacyFlagProvided) {
            return Optional.of("LEGACY_JUKEBOX_FORBIDDEN_IN_PRODUCTION");
        }
        // Row 3 (explicit 0 / -1 is provided=true here, distinct from the -1 unset sentinel)
        if (jukeboxPortProvided
                && (jukeboxPort < 1 || jukeboxPort > 65535 || jukeboxPort == port)) {
            return Optional.of("INVALID_JUKEBOX_PORT");
        }
        boolean validSplitPort = jukeboxPortProvided && jukeboxPort >= 1 && jukeboxPort <= 65535;
        // Row 4
        if (validSplitPort && legacyFlagProvided) {
            return Optional.of("LEGACY_AND_SPLIT_CONFLICT");
        }
        // Row 5
        if (validSplitPort && !jukeboxRootPresent && !legacyFlagProvided) {
            return Optional.of("JUKEBOX_ROOT_REQUIRED");
        }
        // Row 6
        if (!jukeboxPortProvided && !jukeboxRootPresent && legacyFlagProvided) {
            return Optional.of("LEGACY_JUKEBOX_ROOT_REQUIRED");
        }
        // Row 7
        if (!jukeboxPortProvided && jukeboxRootPresent && !legacyFlagProvided) {
            return Optional.of("JUKEBOX_SPLIT_PORT_REQUIRED");
        }
        // Row 10: product CLI has no legacy mode; refuse instead of transitioning.
        if (!jukeboxPortProvided && jukeboxRootPresent && legacyFlagProvided) {
            return Optional.of("LEGACY_JUKEBOX_FORBIDDEN_IN_PRODUCT_CLI");
        }
        // Rows 8 (disabled) and 9 (split) proceed.
        return Optional.empty();
    }

    public static void main(String[] args) throws Exception {
        int port = 8787;
        String inlineSecret = null;
        Path secretFile = null;
        boolean production = false;
        String deploymentId = "deploy-s3-paper-26.2-87";
        long ttl = 120;
        long assetTtl = 3600;
        long voiceAssetTtl = AssetStore.DEFAULT_VOICE_ASSET_TTL_SECONDS;
        int maxBytes = InspectService.DEFAULT_MAX_BYTES;
        long maxTotalBytes = 256L * 1024L * 1024L;
        long maxSubjectBytes = 32L * 1024L * 1024L;
        boolean allowAnonymousToken = false;
        boolean allowDevSecret = false;
        Path packRoot = Path.of("packs");
        Path emojiFixtureDir = null;
        Path jukeboxRoot = null;
        boolean jukeboxPortProvided = false;
        int jukeboxPort = -1;
        boolean legacyFlagProvided = false;
        Path blocksRoot = null;
        long jukeboxStreamDeadlineMs = DEFAULT_JUKEBOX_STREAM_DEADLINE_MS;
        String webhookUrl = System.getenv("FUGU_DISCORD_WEBHOOK");
        Path webhookFile = Path.of("discord-webhook.url");
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--port" -> port = Integer.parseInt(args[++i]);
                case "--secret" -> inlineSecret = args[++i];
                case "--secret-file" -> secretFile = Path.of(args[++i]);
                case "--production" -> production = true;
                case "--deployment-id" -> deploymentId = args[++i];
                case "--ttl-seconds" -> ttl = Long.parseLong(args[++i]);
                case "--asset-ttl-seconds" -> assetTtl = Long.parseLong(args[++i]);
                case "--voice-asset-ttl-seconds" -> {
                    // B-261 rule: a missing/non-numeric/<1 or over-cap (366 days) value falls
                    // back to the 604800 s default with a warning, instead of refusing to
                    // start or keeping garbage.
                    String raw = i + 1 < args.length ? args[++i] : null;
                    Long parsed = tryParseVoiceAssetTtlSeconds(raw);
                    if (parsed == null) {
                        System.err.println(
                                "MediaGateway: invalid --voice-asset-ttl-seconds, using default "
                                        + AssetStore.DEFAULT_VOICE_ASSET_TTL_SECONDS);
                        voiceAssetTtl = AssetStore.DEFAULT_VOICE_ASSET_TTL_SECONDS;
                    } else {
                        voiceAssetTtl = parsed;
                    }
                }
                case "--max-bytes" -> maxBytes = Integer.parseInt(args[++i]);
                case "--max-total-bytes" -> maxTotalBytes = Long.parseLong(args[++i]);
                case "--max-subject-bytes" -> maxSubjectBytes = Long.parseLong(args[++i]);
                case "--allow-anonymous-token" -> allowAnonymousToken = true;
                case "--allow-dev-secret" -> allowDevSecret = true;
                case "--pack-root" -> packRoot = Path.of(args[++i]);
                case "--emoji-fixture-dir" -> emojiFixtureDir = Path.of(args[++i]);
                case "--jukebox-root" -> jukeboxRoot = Path.of(args[++i]);
                case "--jukebox-port" -> {
                    jukeboxPortProvided = true;
                    jukeboxPort = Integer.parseInt(args[++i]);
                }
                // Detected only so the CLI decision table can refuse it (B-221 §3.6 row 10);
                // the product CLI never accepts this as a real mode or transitions to legacy.
                case "--unsafe-allow-legacy-shared-jukebox-for-test-only" -> legacyFlagProvided = true;
                case "--blocks-root" -> blocksRoot = Path.of(args[++i]);
                case "--jukebox-stream-deadline-ms" ->
                        jukeboxStreamDeadlineMs = Long.parseLong(args[++i]);
                case "--discord-webhook-url" -> webhookUrl = args[++i];
                case "--discord-webhook-file" -> webhookFile = Path.of(args[++i]);
                default -> throw new IllegalArgumentException("unknown arg");
            }
        }
        boolean requireProduction =
                requireProductionRequested(System.getenv("FUGU_REQUIRE_PRODUCTION"));
        Optional<String> jukeboxRefusal =
                jukeboxCliRefusal(
                        requireProduction,
                        production,
                        jukeboxPortProvided,
                        jukeboxPort,
                        port,
                        jukeboxRoot != null,
                        legacyFlagProvided);
        if (jukeboxRefusal.isPresent()) {
            System.err.println("MediaGateway refused to start: " + jukeboxRefusal.get());
            System.exit(1);
            return;
        }
        GatewaySecret.Decision secretDecision =
                GatewaySecret.resolve(production, inlineSecret, secretFile, allowDevSecret);
        if (!secretDecision.ok()) {
            System.err.println("MediaGateway refused to start: " + secretDecision.code());
            System.exit(1);
            throw new IllegalStateException(secretDecision.code());
        }
        if ((webhookUrl == null || webhookUrl.isBlank())
                && java.nio.file.Files.isRegularFile(webhookFile)) {
            webhookUrl = java.nio.file.Files.readString(webhookFile).trim();
        }
        if (secretDecision.warning() != null) {
            System.err.println(secretDecision.warning());
        }
        if (production && allowAnonymousToken) {
            System.err.println("MediaGateway refused: --allow-anonymous-token is not allowed with --production");
            System.exit(1);
            return;
        }
        Optional<String> fixtureErr = validateEmojiFixtureDir(production, emojiFixtureDir);
        if (fixtureErr.isPresent()) {
            System.err.println("MediaGateway refused: " + fixtureErr.get());
            System.exit(1);
            return;
        }
        Path assetRoot = Path.of("media-assets");
        ServerConfig config =
                new ServerConfig(
                        port,
                        secretDecision.secret(),
                        deploymentId,
                        ttl,
                        assetTtl,
                        maxBytes,
                        maxTotalBytes,
                        maxSubjectBytes,
                        allowAnonymousToken,
                        packRoot,
                        assetRoot,
                        jukeboxRoot,
                        webhookUrl,
                        production,
                        CONTROL_THREADS,
                        CONTROL_QUEUE_CAPACITY,
                        STREAM_THREADS,
                        STREAM_QUEUE_CAPACITY,
                        JUKEBOX_STREAM_THREADS,
                        JUKEBOX_STREAM_QUEUE_CAPACITY,
                        jukeboxStreamDeadlineMs,
                        emojiFixtureDir,
                        blocksRoot,
                        jukeboxPort,
                        false,
                        voiceAssetTtl);
        if (blocksRoot != null) {
            config = config.withBlocksRoot(blocksRoot);
        }
        RunningServer running = startServer(config);
        DiscordWebhookPoster discord = new DiscordWebhookPoster(webhookUrl == null ? "" : webhookUrl);
        System.out.println(
                "MediaGateway listening on http://127.0.0.1:"
                        + running.port()
                        + " deployment="
                        + deploymentId
                        + " assets="
                        + assetRoot.toAbsolutePath()
                        + " assetTtlSec="
                        + assetTtl
                        + " voiceAssetTtlSec="
                        + voiceAssetTtl
                        + " discord="
                        + discord.enabled()
                        + " jukebox="
                        + running.jukeboxEnabled()
                        + " jukeboxMode="
                        + running.jukeboxMode()
                        + " jukeboxPort="
                        + running.jukeboxPort()
                        + " production="
                        + production);
    }

    public static RunningServer startServer(ServerConfig config) throws IOException {
        return startServer(config, null);
    }

    static RunningServer startServer(
            ServerConfig config, JukeboxMediaHandler customJukeboxHandler) throws IOException {
        Objects.requireNonNull(config, "config");
        Optional<String> fixtureErr =
                validateEmojiFixtureDir(config.production(), config.emojiFixtureDir());
        if (fixtureErr.isPresent()) {
            throw new IllegalArgumentException(fixtureErr.get());
        }
        final boolean anonymousTokensAllowed = config.allowAnonymousToken();
        final String controlSecret = Objects.requireNonNull(config.secret(), "secret");
        final String deploymentId = Objects.requireNonNull(config.deploymentId(), "deploymentId");
        TokenService tokens = new TokenService(controlSecret, deploymentId, config.ttlSeconds());
        TokenRateGate tokenGate = new TokenRateGate(10, 60_000L);
        TokenRateGate uploadGate = new TokenRateGate(20, 60_000L);
        TokenRateGate discordPostGate = new TokenRateGate(10, 10_000L);
        TokenRateGate grantUseGate = new TokenRateGate(8, 600_000L);
        PackAdmission packAdmission = new PackAdmission();
        ScheduledExecutorService deadlineScheduler =
                JukeboxMediaHandler.createDeadlineScheduler("fugu-stream-deadline");
        final int maxBody = config.maxBytes();
        InspectService inspect = new InspectService(maxBody);
        Path assetRoot = config.assetRoot() == null ? Path.of("media-assets") : config.assetRoot();
        AssetStore assets =
                new AssetStore(
                        assetRoot,
                        config.assetTtlSeconds(),
                        config.voiceAssetTtlSeconds(),
                        () -> System.currentTimeMillis() / 1000L,
                        config.maxTotalBytes(),
                        config.maxSubjectBytes());
        Path packs =
                (config.packRoot() == null ? Path.of("packs") : config.packRoot())
                        .toAbsolutePath()
                        .normalize();
        EmojiCatalogStore emojiCatalog = new EmojiCatalogStore();
        EmojiProxyService emojiProxy =
                new EmojiProxyService(
                        emojiCatalog,
                        assetRoot.resolve("emoji-cache"),
                        config.emojiFixtureDir());
        TokenRateGate emojiRateGate = new TokenRateGate(120, 10_000L);
        Semaphore emojiConcurrencyGate = new Semaphore(8);
        DiscordWebhookPoster discord =
                new DiscordWebhookPoster(config.webhookUrl() == null ? "" : config.webhookUrl());
        // B-221 §3.6 layer 2 modes. The product server has only disabled/split: the old
        // co-located legacy handler is not shipped in the product JAR, so a legacy flag
        // reaching this layer is refused fail-closed instead of ever serving audio on main.
        // A custom handler is mounted only on the dedicated listener.
        if (config.allowLegacySharedJukeboxForTestOnly()) {
            throw new IllegalArgumentException("LEGACY_JUKEBOX_FORBIDDEN_IN_PRODUCT");
        }
        final boolean splitMode = config.jukeboxPort() >= 0;
        final String jukeboxMode = splitMode ? "split-loopback" : "disabled";
        if (customJukeboxHandler != null && !splitMode) {
            throw new IllegalArgumentException("CUSTOM_JUKEBOX_HANDLER_REQUIRES_SPLIT_JUKEBOX");
        }
        JukeboxMediaHandler jukeboxHandler = null;
        HttpServer jukeboxServer = null;
        if (splitMode) {
            jukeboxHandler =
                    customJukeboxHandler != null
                            ? customJukeboxHandler
                            : new JukeboxMediaHandler(
                                    config.jukeboxRoot(),
                                    controlSecret,
                                    deploymentId,
                                    config.jukeboxStreamDeadlineMs(),
                                    deadlineScheduler);
            jukeboxServer =
                    HttpServer.create(
                            new InetSocketAddress("127.0.0.1", config.jukeboxPort()), 128);
        }
        final boolean jukeboxEnabled = !"disabled".equals(jukeboxMode);
        Path blocksRootResolved =
                config.blocksRoot() != null
                        ? config.blocksRoot()
                        : assetRoot.resolve("blocks");
        BlockTextureStore blockTextureStore = new BlockTextureStore(blocksRootResolved);
        BlockTextureHandler blockTextureHandler =
                new BlockTextureHandler(blockTextureStore, controlSecret, deploymentId);
        ThreadPoolExecutor controlExecutor =
                newBoundedPool(
                        Math.max(1, config.controlThreads()),
                        Math.max(1, config.controlQueueCapacity()),
                        "fugu-control-");
        ThreadPoolExecutor streamExecutor =
                newBoundedPool(
                        Math.max(1, config.streamThreads()),
                        Math.max(1, config.streamQueueCapacity()),
                        "fugu-stream-");
        ThreadPoolExecutor jukeboxStreamExecutor =
                newBoundedPool(
                        Math.max(1, config.jukeboxStreamThreads()),
                        Math.max(1, config.jukeboxStreamQueueCapacity()),
                        "fugu-jukebox-stream-");
        ThreadPoolExecutor blockTextureExecutor =
                newBoundedPool(
                        Math.max(1, BLOCK_TEXTURE_THREADS),
                        Math.max(1, BLOCK_TEXTURE_QUEUE_CAPACITY),
                        "fugu-block-texture-");
        ExecutorService dispatchExecutor =
                Executors.newThreadPerTaskExecutor(
                        Thread.ofVirtual().name("fugu-http-dispatch-", 0).factory());
        ScheduledExecutorService sweeper =
                Executors.newSingleThreadScheduledExecutor(
                        r -> {
                            Thread t = new Thread(r, "fugu-media-ttl-sweeper");
                            t.setDaemon(true);
                            return t;
                        });
        long sweepPeriod = Math.min(30, Math.max(5, config.assetTtlSeconds() / 4));
        sweeper.scheduleAtFixedRate(
                () -> {
                    try {
                        int n = assets.purgeExpired();
                        if (n > 0) {
                            System.out.println("asset TTL purged=" + n);
                        }
                    } catch (Exception ex) {
                        System.err.println("asset TTL purge failed: " + ex.getMessage());
                    }
                },
                sweepPeriod,
                sweepPeriod,
                TimeUnit.SECONDS);
        sweeper.scheduleAtFixedRate(
                () -> {
                    try {
                        int n =
                                blockTextureStore.sweepExpired(
                                        CustomBlockContract.GATEWAY_SWEEP_BATCH_LIMIT);
                        if (n > 0) {
                            System.out.println("block texture sweep reclaimed=" + n);
                        }
                    } catch (Exception ex) {
                        System.err.println("block texture sweep failed: " + ex.getMessage());
                    }
                },
                CustomBlockContract.GATEWAY_SWEEP_INTERVAL_SECONDS,
                CustomBlockContract.GATEWAY_SWEEP_INTERVAL_SECONDS,
                TimeUnit.SECONDS);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", config.port()), 128);
        server.createContext(
                "/health",
                routed(
                        controlExecutor,
                        ex ->
                                writeJson(
                                        ex,
                                        200,
                                        "{\"ok\":true,\"service\":\"MediaGateway\",\"discord\":"
                                                + discord.enabled()
                                                + ",\"jukebox\":"
                                                + jukeboxEnabled
                                                + ",\"jukeboxMode\":\""
                                                + jukeboxMode
                                                + "\",\"assetTtlSec\":"
                                                + assets.assetTtlSeconds()
                                                + ",\"voiceAssetTtlSec\":"
                                                + assets.voiceAssetTtlSeconds()
                                                + ",\"voiceMaxBytes\":"
                                                + InspectService.MAX_VOICE_BYTES
                                                + ",\"voiceMaxDurationMs\":"
                                                + InspectService.MAX_VOICE_DURATION_MS
                                                + ",\"assets\":"
                                                + assets.liveCount()
                                                + ",\"liveBytes\":"
                                                + assets.liveBytes()
                                                + ",\"maxTotalBytes\":"
                                                + assets.maxTotalBytes()
                                                + ",\"maxSubjectBytes\":"
                                                + assets.maxSubjectBytes()
                                                + ",\"emojis\":"
                                                + emojiCatalog.size()
                                                + "}")));
        server.createContext(
                "/packs/",
                routed(
                        streamExecutor,
                        ex ->
                                servePack(
                                        ex,
                                        packs,
                                        packAdmission,
                                        deadlineScheduler,
                                        DEFAULT_PACK_STREAM_DEADLINE_MS)));
        String dep = deploymentId;
        final long controlDeadlineMs = 15_000L;
        final long uploadDeadlineMs = 30_000L;
        server.createContext(
                "/v1/token",
                routed(
                        controlExecutor,
                        deadlineScheduler,
                        controlDeadlineMs,
                ex -> {
                    if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
                        writeJson(ex, 405, "{\"ok\":false,\"code\":\"METHOD\"}");
                        return;
                    }
                    Headers headers = ex.getRequestHeaders();
                    String control = headers.getFirst("X-Fugu-Media-Secret");
                    String auth = headers.getFirst("Authorization");
                    String sub;
                    if (secretMatches(control, controlSecret)) {
                        String body = readSmallJsonOrNull(ex);
                        if (body == null) {
                            writeJson(ex, 413, "{\"ok\":false,\"code\":\"BODY_TOO_LARGE\"}");
                            return;
                        }
                        sub = TokenService.extractString(body.isBlank() ? "{\"sub\":\"\"}" : body, "sub");
                    } else if (auth != null && auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
                        String grant = auth.substring(7).trim();
                        MediaGrant.Parsed parsed =
                                MediaGrant.parse(
                                        controlSecret,
                                        grant,
                                        dep,
                                        Instant.now().getEpochSecond());
                        if (parsed.error().isPresent()) {
                            writeJson(ex, 401, "{\"ok\":false,\"code\":\"BAD_GRANT\"}");
                            return;
                        }
                        String drained = readSmallJsonOrNull(ex);
                        if (drained == null) {
                            writeJson(ex, 413, "{\"ok\":false,\"code\":\"BODY_TOO_LARGE\"}");
                            return;
                        }
                        MediaGrant.Claims claims = parsed.claims().orElseThrow();
                        if (!grantUseGate.allow(claims.jti(), System.currentTimeMillis())) {
                            writeJson(ex, 429, "{\"ok\":false,\"code\":\"GRANT_REPLAY\"}");
                            return;
                        }
                        sub = claims.subject();
                    } else if (anonymousTokensAllowed) {
                        String body = readSmallJsonOrNull(ex);
                        if (body == null) {
                            writeJson(ex, 413, "{\"ok\":false,\"code\":\"BODY_TOO_LARGE\"}");
                            return;
                        }
                        sub = TokenService.extractString(body.isBlank() ? "{\"sub\":\"\"}" : body, "sub");
                    } else {
                        writeJson(ex, 401, "{\"ok\":false,\"code\":\"NO_AUTH\"}");
                        return;
                    }
                    String canonicalSub = GatewayActions.canonicalUuid(sub);
                    if (canonicalSub == null) {
                        writeJson(ex, 400, "{\"ok\":false,\"code\":\"BAD_SUB\"}");
                        return;
                    }
                    if (!tokenGate.allow(canonicalSub, System.currentTimeMillis())) {
                        writeJson(ex, 429, "{\"ok\":false,\"code\":\"RATE_LIMIT\"}");
                        return;
                    }
                    String token = tokens.issue(canonicalSub, "media-upload");
                    writeJson(
                            ex,
                            200,
                            "{\"ok\":true,\"token\":\""
                                    + token
                                    + "\",\"aud\":\"media-upload\",\"dep\":\""
                                    + dep
                                    + "\"}");
                }));
        server.createContext(
                "/v1/token/validate",
                routed(
                        controlExecutor,
                        deadlineScheduler,
                        controlDeadlineMs,
                ex -> {
                    if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
                        writeJson(ex, 405, "{\"ok\":false,\"code\":\"METHOD\"}");
                        return;
                    }
                    if (!secretMatches(
                            ex.getRequestHeaders().getFirst("X-Fugu-Media-Secret"),
                            controlSecret)) {
                        writeJson(ex, 401, "{\"ok\":false,\"code\":\"BAD_SECRET\"}");
                        return;
                    }
                    String body = readSmallJsonOrNull(ex);
                    if (body == null) {
                        writeJson(ex, 413, "{\"ok\":false,\"code\":\"BODY_TOO_LARGE\"}");
                        return;
                    }
                    String token = TokenService.extractString(body, "token");
                    Optional<String> err = tokens.validate(token, "media-upload", dep);
                    if (err.isPresent()) {
                        writeJson(ex, 401, "{\"ok\":false,\"code\":\"" + err.get() + "\"}");
                    } else {
                        writeJson(ex, 200, "{\"ok\":true}");
                    }
                }));
        server.createContext(
                "/v1/inspect",
                routed(
                        controlExecutor,
                        deadlineScheduler,
                        controlDeadlineMs,
                ex -> {
                    if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
                        writeJson(ex, 405, "{\"ok\":false,\"code\":\"METHOD\"}");
                        return;
                    }
                    Headers headers = ex.getRequestHeaders();
                    String control = headers.getFirst("X-Fugu-Media-Secret");
                    if (!secretMatches(control, controlSecret)) {
                        writeJson(ex, 401, "{\"ok\":false,\"code\":\"BAD_SECRET\"}");
                        return;
                    }
                    String ctype = headers.getFirst("Content-Type");
                    byte[] raw = readLimited(ex.getRequestBody(), maxBody + 1);
                    InspectService.Result result = inspect.inspect(raw, ctype);
                    // Legacy contract: /v1/inspect rejects with 400 even for OVERSIZED;
                    // only /v1/upload maps OVERSIZED/VOICE_OVERSIZED to 413.
                    int status = result.ok() ? 200 : 400;
                    StringBuilder json =
                            new StringBuilder(
                                    "{\"ok\":"
                                            + result.ok()
                                            + ",\"code\":\""
                                            + result.code()
                                            + "\",\"detail\":\""
                                            + escape(result.detail())
                                            + "\"");
                    if (result.ok() && InspectService.VOICE_MIME.equals(result.effectiveMime())) {
                        json.append(",\"durationMs\":").append(result.durationMs());
                    }
                    json.append('}');
                    writeJson(ex, status, json.toString());
                }));
        server.createContext(
                "/v1/upload",
                routed(
                        streamExecutor,
                        deadlineScheduler,
                        uploadDeadlineMs,
                ex -> {
                    if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
                        writeJson(ex, 405, "{\"ok\":false,\"code\":\"METHOD\"}");
                        return;
                    }
                    String length = ex.getRequestHeaders().getFirst("Content-Length");
                    if (length != null) {
                        try {
                            long declaredLength = Long.parseLong(length);
                            if (declaredLength > maxBody) {
                                String declaredType = ex.getRequestHeaders().getFirst("Content-Type");
                                boolean voiceDeclared =
                                        declaredType != null
                                                && declaredType
                                                        .split(";", 2)[0]
                                                        .trim()
                                                        .equalsIgnoreCase(InspectService.VOICE_MIME);
                                if (voiceDeclared && declaredLength > InspectService.MAX_VOICE_BYTES) {
                                    writeJson(
                                            ex, 413, "{\"ok\":false,\"code\":\"VOICE_OVERSIZED\"}");
                                } else {
                                    writeJson(ex, 413, "{\"ok\":false,\"code\":\"OVERSIZED\"}");
                                }
                                return;
                            }
                        } catch (NumberFormatException ignored) {
                            // Let the body reader handle a malformed length.
                        }
                    }
                    String auth = ex.getRequestHeaders().getFirst("Authorization");
                    if (auth == null || !auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
                        writeJson(ex, 401, "{\"ok\":false,\"code\":\"NO_TOKEN\"}");
                        return;
                    }
                    String token = auth.substring(7).trim();
                    TokenService.ParsedToken parsed = tokens.parse(token, "media-upload", dep);
                    if (parsed.error().isPresent()) {
                        writeJson(ex, 401, "{\"ok\":false,\"code\":\"" + parsed.error().get() + "\"}");
                        return;
                    }
                    TokenService.Claims claims = parsed.claims().orElseThrow();
                    if (!uploadGate.allow(claims.subject(), System.currentTimeMillis())) {
                        writeJson(ex, 429, "{\"ok\":false,\"code\":\"RATE_LIMIT\"}");
                        return;
                    }
                    if (!assets.consumeJti(claims.jti(), claims.exp())) {
                        writeJson(ex, 401, "{\"ok\":false,\"code\":\"TOKEN_REPLAY\"}");
                        return;
                    }
                    String ctype = ex.getRequestHeaders().getFirst("Content-Type");
                    byte[] raw = readLimited(ex.getRequestBody(), maxBody + 1);
                    InspectService.Result result = inspect.inspect(raw, ctype);
                    if (!result.ok()) {
                        int status =
                                ("OVERSIZED".equals(result.code())
                                                || "VOICE_OVERSIZED".equals(result.code()))
                                        ? 413
                                        : 400;
                        writeJson(
                                ex,
                                status,
                                "{\"ok\":false,\"code\":\""
                                        + result.code()
                                        + "\",\"detail\":\""
                                        + escape(result.detail())
                                        + "\"}");
                        return;
                    }
                    String mime = result.effectiveMime();
                    try {
                        AssetStore.AssetMeta meta =
                                InspectService.VOICE_MIME.equals(mime)
                                        ? assets.putVoice(
                                                raw,
                                                claims.subject(),
                                                result.durationMs(),
                                                result.waveformBase64())
                                        : assets.put(raw, mime, claims.subject());
                        StringBuilder json =
                                new StringBuilder(
                                        "{\"ok\":true,\"assetId\":\""
                                                + meta.assetId()
                                                + "\",\"mime\":\""
                                                + meta.mime()
                                                + "\",\"bytes\":"
                                                + meta.bytes());
                        if (meta.isVoice()) {
                            json.append(",\"durationMs\":").append(meta.durationMs());
                        }
                        json.append(",\"expires\":").append(meta.expiresEpochSec()).append('}');
                        writeJson(ex, 200, json.toString());
                    } catch (AssetStore.QuotaExceededException quota) {
                        writeJson(ex, 507, "{\"ok\":false,\"code\":\"QUOTA\"}");
                    } catch (IOException ioe) {
                        writeJson(ex, 500, "{\"ok\":false,\"code\":\"STORE_FAIL\"}");
                    }
                }));
        HttpHandler assetHandler =
                ex -> {
                    String path = ex.getRequestURI().getPath();
                    String[] parts = path.split("/");
                    // /v1/assets/{id}/meta  or  /v1/assets/{id}
                    if (parts.length < 4) {
                        writeJson(ex, 404, "{\"ok\":false,\"code\":\"NOT_FOUND\"}");
                        return;
                    }
                    String id = parts[3];
                    boolean metaPath = parts.length >= 5 && "meta".equals(parts[4]);
                    boolean bytesPath = parts.length >= 5 && "bytes".equals(parts[4]);
                    boolean readTokenPath = parts.length >= 5 && "read-token".equals(parts[4]);
                    String method = ex.getRequestMethod();
                    if ("GET".equalsIgnoreCase(method) && bytesPath) {
                        String auth = ex.getRequestHeaders().getFirst("Authorization");
                        String accept = ex.getRequestHeaders().getFirst("Accept");
                        int maxEdge = 0;
                        String query = ex.getRequestURI().getRawQuery();
                        if (query != null) {
                            for (String part : query.split("&")) {
                                if (!part.startsWith("maxEdge=")) {
                                    continue;
                                }
                                try {
                                    maxEdge = Integer.parseInt(part.substring("maxEdge=".length()));
                                } catch (NumberFormatException ex2) {
                                    writeJson(ex, 400, "{\"ok\":false,\"code\":\"BAD_MAX_EDGE\"}");
                                    return;
                                }
                                if (maxEdge < 64 || maxEdge > 2048) {
                                    writeJson(ex, 400, "{\"ok\":false,\"code\":\"BAD_MAX_EDGE\"}");
                                    return;
                                }
                            }
                        }
                        GatewayActions.Reply reply =
                                GatewayActions.previewBytes(
                                        tokens, assets, dep, id, auth, accept, maxEdge);
                        writeReply(ex, reply);
                        return;
                    }
                    if ("POST".equalsIgnoreCase(method) && readTokenPath) {
                        String hdr = ex.getRequestHeaders().getFirst("X-Fugu-Media-Secret");
                        if (!secretMatches(hdr, controlSecret)) {
                            writeJson(ex, 401, "{\"ok\":false,\"code\":\"BAD_SECRET\"}");
                            return;
                        }
                        String req = readSmallJson(ex);
                        String sub = TokenService.extractString(req, "sub");
                        GatewayActions.Reply reply = GatewayActions.readToken(tokens, assets, id, sub);
                        writeReply(ex, reply);
                        return;
                    }
                    if ("GET".equalsIgnoreCase(method) && metaPath) {
                        Optional<AssetStore.GoneReason> gone = assets.goneReason(id);
                        if (gone.isPresent()) {
                            writeJson(
                                    ex,
                                    410,
                                    "{\"ok\":false,\"code\":\"ASSET_"
                                            + gone.get().name()
                                            + "\",\"assetId\":\""
                                            + id
                                            + "\"}");
                            return;
                        }
                        Optional<AssetStore.AssetMeta> meta = assets.get(id);
                        if (meta.isEmpty()) {
                            writeJson(ex, 404, "{\"ok\":false,\"code\":\"UNKNOWN_ASSET\"}");
                            return;
                        }
                        AssetStore.AssetMeta m = meta.get();
                        boolean trusted =
                                secretMatches(
                                        ex.getRequestHeaders().getFirst("X-Fugu-Media-Secret"),
                                        controlSecret);
                        StringBuilder json =
                                new StringBuilder(
                                        "{\"ok\":true,\"assetId\":\""
                                                + m.assetId()
                                                + "\",\"mime\":\""
                                                + m.mime()
                                                + "\",\"bytes\":"
                                                + m.bytes());
                        if (m.isVoice()) {
                            json.append(",\"durationMs\":").append(m.durationMs());
                        }
                        if (trusted) {
                            json.append(",\"sub\":\"")
                                    .append(escape(m.subject()))
                                    .append("\",\"expires\":")
                                    .append(m.expiresEpochSec());
                        }
                        json.append('}');
                        writeJson(ex, 200, json.toString());
                        return;
                    }
                    if ("DELETE".equalsIgnoreCase(method) && !metaPath && parts.length == 4) {
                        String hdr = ex.getRequestHeaders().getFirst("X-Fugu-Media-Secret");
                        if (!secretMatches(hdr, controlSecret)) {
                            writeJson(ex, 401, "{\"ok\":false,\"code\":\"BAD_SECRET\"}");
                            return;
                        }
                        String canonicalId = GatewayActions.canonicalUuid(id);
                        if (canonicalId == null) {
                            writeJson(ex, 400, "{\"ok\":false,\"code\":\"BAD_ASSET\"}");
                            return;
                        }
                        id = canonicalId;
                        try {
                            boolean deleted = assets.delete(id);
                            if (!deleted) {
                                Optional<AssetStore.GoneReason> gone = assets.goneReason(id);
                                if (gone.isPresent()) {
                                    writeJson(
                                            ex,
                                            410,
                                            "{\"ok\":false,\"code\":\"ASSET_"
                                                    + gone.get().name()
                                                    + "\",\"assetId\":\""
                                                    + id
                                                    + "\"}");
                                } else {
                                    writeJson(ex, 404, "{\"ok\":false,\"code\":\"UNKNOWN_ASSET\"}");
                                }
                                return;
                            }
                            writeJson(
                                    ex,
                                    200,
                                    "{\"ok\":true,\"assetId\":\""
                                            + id
                                            + "\",\"deleted\":true,\"tombstone\":\"DELETED\"}");
                        } catch (IOException ioe) {
                            writeJson(ex, 500, "{\"ok\":false,\"code\":\"DELETE_FAIL\"}");
                        }
                        return;
                    }
                    writeJson(ex, 405, "{\"ok\":false,\"code\":\"METHOD\"}");
                };
        server.createContext(
                "/v1/assets/",
                ex -> {
                    String path = ex.getRequestURI().getPath();
                    String[] parts = path == null ? new String[0] : path.split("/");
                    boolean bytesPath = parts.length >= 5 && "bytes".equals(parts[4]);
                    dispatch(
                            ex,
                            bytesPath ? streamExecutor : controlExecutor,
                            deadlineScheduler,
                            bytesPath ? uploadDeadlineMs : controlDeadlineMs,
                            assetHandler);
                });
        server.createContext(
                "/v1/view/",
                routed(
                        streamExecutor,
                        deadlineScheduler,
                        uploadDeadlineMs,
                        createViewHandler(tokens, assets, dep)));
        server.createContext(
                "/v1/discord/import",
                routed(
                        controlExecutor,
                        deadlineScheduler,
                        uploadDeadlineMs,
                ex -> {
                    if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
                        writeJson(ex, 405, "{\"ok\":false,\"code\":\"METHOD\"}");
                        return;
                    }
                    String hdr = ex.getRequestHeaders().getFirst("X-Fugu-Media-Secret");
                    if (!secretMatches(hdr, controlSecret)) {
                        writeJson(ex, 401, "{\"ok\":false,\"code\":\"BAD_SECRET\"}");
                        return;
                    }
                    String req = readSmallJson(ex);
                    String url = TokenService.extractString(req, "url");
                    String sub = TokenService.extractString(req, "sub");
                    GatewayActions.Reply reply =
                            GatewayActions.importUrl(
                                    tokens,
                                    assets,
                                    inspect,
                                    url,
                                    sub,
                                    DiscordCdnFetcher.http(3000, 15000, maxBody),
                                    maxBody);
                    writeReply(ex, reply);
                }));
        server.createContext(
                "/v1/emoji/catalog",
                routed(
                        controlExecutor,
                        deadlineScheduler,
                        controlDeadlineMs,
                        ex -> {
                            if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
                                writeJson(ex, 405, "{\"ok\":false,\"code\":\"METHOD\"}");
                                return;
                            }
                            String hdr = ex.getRequestHeaders().getFirst("X-Fugu-Media-Secret");
                            if (!secretMatches(hdr, controlSecret)) {
                                writeJson(ex, 401, "{\"ok\":false,\"code\":\"BAD_SECRET\"}");
                                return;
                            }
                            String length = ex.getRequestHeaders().getFirst("Content-Length");
                            if (length != null) {
                                try {
                                    if (Long.parseLong(length) > EmojiProxyService.MAX_CATALOG_BYTES) {
                                        writeJson(ex, 413, "{\"ok\":false,\"code\":\"BODY_TOO_LARGE\"}");
                                        return;
                                    }
                                } catch (NumberFormatException ignored) {
                                    // Let the body reader handle a malformed length.
                                }
                            }
                            byte[] raw = readLimited(ex.getRequestBody(), EmojiProxyService.MAX_CATALOG_BYTES + 1);
                            writeEmojiReply(ex, emojiProxy.handleCatalog(raw));
                        }));
        server.createContext(
                "/v1/emoji/",
                routed(
                        streamExecutor,
                        deadlineScheduler,
                        uploadDeadlineMs,
                        ex -> {
                            if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
                                writeJson(ex, 405, "{\"ok\":false,\"code\":\"METHOD\"}");
                                return;
                            }
                            String auth = ex.getRequestHeaders().getFirst("Authorization");
                            if (auth == null || !auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
                                writeJson(ex, 401, "{\"ok\":false,\"code\":\"NO_TOKEN\"}");
                                return;
                            }
                            String grant = auth.substring(7).trim();
                            MediaGrant.Parsed parsed =
                                    MediaGrant.parse(
                                            controlSecret, grant, dep, Instant.now().getEpochSecond());
                            if (parsed.error().isPresent()) {
                                writeJson(ex, 401, "{\"ok\":false,\"code\":\"BAD_GRANT\"}");
                                return;
                            }
                            MediaGrant.Claims claims = parsed.claims().orElseThrow();
                            if (!emojiRateGate.allow(claims.subject(), System.currentTimeMillis())) {
                                writeJson(ex, 429, "{\"ok\":false,\"code\":\"RATE_LIMIT\"}");
                                return;
                            }
                            if (!emojiConcurrencyGate.tryAcquire()) {
                                writeJson(ex, 429, "{\"ok\":false,\"code\":\"BUSY\"}");
                                return;
                            }
                            try {
                                String path = ex.getRequestURI().getPath();
                                String id = path.startsWith("/v1/emoji/") ? path.substring("/v1/emoji/".length()) : "";
                                Boolean animParam = null;
                                String query = ex.getRequestURI().getRawQuery();
                                if (query != null) {
                                    for (String part : query.split("&")) {
                                        if (!part.startsWith("anim=")) {
                                            continue;
                                        }
                                        String val = part.substring("anim=".length());
                                        if ("1".equals(val)) {
                                            animParam = Boolean.TRUE;
                                        } else if ("0".equals(val)) {
                                            animParam = Boolean.FALSE;
                                        } else {
                                            writeJson(ex, 400, "{\"ok\":false,\"code\":\"BAD_PARAM\"}");
                                            return;
                                        }
                                    }
                                }
                                String accept = ex.getRequestHeaders().getFirst("Accept");
                                String ifNoneMatch = ex.getRequestHeaders().getFirst("If-None-Match");
                                writeEmojiReply(ex, emojiProxy.handleGet(id, animParam, accept, ifNoneMatch));
                            } finally {
                                emojiConcurrencyGate.release();
                            }
                        }));
        server.createContext(
                "/v1/discord/post",
                routed(
                        controlExecutor,
                        deadlineScheduler,
                        uploadDeadlineMs,
                ex -> {
                    if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
                        writeJson(ex, 405, "{\"ok\":false,\"code\":\"METHOD\"}");
                        return;
                    }
                    String hdr = ex.getRequestHeaders().getFirst("X-Fugu-Media-Secret");
                    if (!secretMatches(hdr, controlSecret)) {
                        writeJson(ex, 401, "{\"ok\":false,\"code\":\"BAD_SECRET\"}");
                        return;
                    }
                    if (!discordPostGate.allow("post", System.currentTimeMillis())) {
                        writeJson(ex, 429, "{\"ok\":false,\"code\":\"RATE_LIMIT\"}");
                        return;
                    }
                    if (!discord.enabled()) {
                        writeJson(ex, 503, "{\"ok\":false,\"code\":\"DISCORD_DISABLED\"}");
                        return;
                    }
                    String req = readSmallJsonOrNull(ex);
                    if (req == null) {
                        writeJson(ex, 413, "{\"ok\":false,\"code\":\"BODY_TOO_LARGE\"}");
                        return;
                    }
                    String assetId = TokenService.extractString(req, "assetId");
                    String caption = TokenService.extractString(req, "caption");
                    if (assetId == null || assetId.isBlank()) {
                        writeJson(ex, 400, "{\"ok\":false,\"code\":\"NO_ASSET\"}");
                        return;
                    }
                    Optional<AssetStore.GoneReason> gone = assets.goneReason(assetId);
                    if (gone.isPresent()) {
                        writeJson(
                                ex,
                                410,
                                "{\"ok\":false,\"code\":\"ASSET_"
                                        + gone.get().name()
                                        + "\",\"assetId\":\""
                                        + assetId
                                        + "\"}");
                        return;
                    }
                    Optional<AssetStore.AssetMeta> meta = assets.get(assetId);
                    Optional<byte[]> bytes;
                    try {
                        bytes = assets.readBytes(assetId);
                    } catch (IOException ioe) {
                        writeJson(ex, 500, "{\"ok\":false,\"code\":\"READ_FAIL\"}");
                        return;
                    }
                    if (meta.isEmpty() || bytes.isEmpty()) {
                        writeJson(ex, 404, "{\"ok\":false,\"code\":\"UNKNOWN_ASSET\"}");
                        return;
                    }
                    String filename = assets.filename(assetId).orElse(assetId + ".bin");
                    String captionOrDefault =
                            caption == null ? ("Fugu upload assetId=" + assetId) : caption;
                    boolean voice = meta.get().isVoice();
                    try {
                        DiscordWebhookPoster.Result posted =
                                voice
                                        ? discord.postVoice(
                                                bytes.get(),
                                                captionOrDefault,
                                                meta.get().durationMs(),
                                                meta.get().waveformBase64())
                                        : discord.post(
                                                bytes.get(), filename, meta.get().mime(), captionOrDefault);
                        if (!posted.ok()) {
                            writeJson(
                                    ex,
                                    502,
                                    "{\"ok\":false,\"code\":\""
                                            + posted.code()
                                            + "\",\"detail\":\""
                                            + escape(posted.detail())
                                            + "\"}");
                            return;
                        }
                        String att =
                                posted.attachmentUrl() == null ? "" : posted.attachmentUrl();
                        String msg = posted.messageUrl() == null ? "" : posted.messageUrl();
                        String mid = posted.messageId() == null ? "" : posted.messageId();
                        StringBuilder json =
                                new StringBuilder(
                                        "{\"ok\":true,\"assetId\":\""
                                                + assetId
                                                + "\",\"messageUrl\":\""
                                                + escape(msg)
                                                + "\",\"attachmentUrl\":\""
                                                + escape(att)
                                                + "\",\"messageId\":\""
                                                + escape(mid)
                                                + "\"");
                        if (voice) {
                            json.append(",\"voiceMessage\":").append(posted.voiceMessage());
                        }
                        json.append('}');
                        writeJson(ex, 200, json.toString());
                    } catch (IOException ioe) {
                        writeJson(
                                ex,
                                502,
                                "{\"ok\":false,\"code\":\"DISCORD_IO\",\"detail\":\""
                                        + escape(ioe.getMessage())
                                        + "\"}");
                    }
                }));
        // Main-listener isolation (B-221 §3.6): the main listener always answers
        // 404 JUKEBOX_PATH_ISOLATED for /v1/jukebox and /v1/jukebox/*, regardless of
        // --production. The product has no co-located legacy handler on this listener.
        server.createContext(
                "/v1/jukebox/", routed(jukeboxStreamExecutor, MediaGatewayMain::jukeboxIsolated));
        server.createContext(
                "/v1/jukebox", routed(jukeboxStreamExecutor, MediaGatewayMain::jukeboxIsolated));
        if (jukeboxServer != null) {
            final JukeboxMediaHandler dedicatedJukeboxHandler = jukeboxHandler;
            // Dedicated loopback listener: only GET|HEAD audio/cover media routes (the
            // handler itself enforces method/token/hash and returns 405/401/400 there).
            // Every other path is 404 and never reaches the main-listener handlers.
            HttpHandler dedicatedEndpoint =
                    ex -> {
                        String raw = ex.getRequestURI().getRawPath();
                        if (raw != null
                                && (raw.startsWith("/v1/jukebox/audio/")
                                        || raw.startsWith("/v1/jukebox/cover/"))) {
                            dedicatedJukeboxHandler.handle(ex);
                        } else if ("HEAD".equalsIgnoreCase(ex.getRequestMethod())) {
                            byte[] bytes =
                                    "{\"ok\":false,\"code\":\"NOT_FOUND\"}"
                                            .getBytes(StandardCharsets.UTF_8);
                            Headers rsp = ex.getResponseHeaders();
                            rsp.set("Content-Type", "application/json; charset=utf-8");
                            rsp.set("Content-Length", Integer.toString(bytes.length));
                            ex.sendResponseHeaders(404, -1);
                            ex.close();
                        } else {
                            writeJson(ex, 404, "{\"ok\":false,\"code\":\"NOT_FOUND\"}");
                        }
                    };
            jukeboxServer.createContext("/", routed(jukeboxStreamExecutor, dedicatedEndpoint));
            jukeboxServer.setExecutor(dispatchExecutor);
        }
        server.createContext(
                "/v1/blocks/textures/",
                routed(
                        blockTextureExecutor,
                        deadlineScheduler,
                        DEFAULT_BLOCK_TEXTURE_DEADLINE_MS,
                        blockTextureHandler));
        server.setExecutor(dispatchExecutor);
        server.start();
        if (jukeboxServer != null) {
            jukeboxServer.start();
        }
        return new RunningServer(
                server,
                dispatchExecutor,
                controlExecutor,
                streamExecutor,
                jukeboxStreamExecutor,
                sweeper,
                deadlineScheduler,
                jukeboxHandler,
                packAdmission,
                blockTextureExecutor,
                blockTextureHandler,
                blockTextureStore,
                jukeboxServer,
                jukeboxMode);
    }

    private static ThreadPoolExecutor newBoundedPool(
            int threads, int queueCapacity, String namePrefix) {
        AtomicInteger seq = new AtomicInteger(1);
        ThreadFactory factory =
                r -> {
                    Thread t = new Thread(r, namePrefix + seq.getAndIncrement());
                    t.setDaemon(true);
                    return t;
                };
        return new ThreadPoolExecutor(
                threads,
                threads,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(queueCapacity),
                factory,
                new ThreadPoolExecutor.AbortPolicy());
    }

    private static HttpHandler routed(ExecutorService target, HttpHandler delegate) {
        return ex -> dispatch(ex, target, null, 0L, delegate);
    }

    private static HttpHandler routed(
            ExecutorService target,
            ScheduledExecutorService deadlineScheduler,
            long deadlineMs,
            HttpHandler delegate) {
        return ex -> dispatch(ex, target, deadlineScheduler, deadlineMs, delegate);
    }

    static void dispatch(
            HttpExchange ex,
            ExecutorService target,
            ScheduledExecutorService deadlineScheduler,
            long deadlineMs,
            HttpHandler delegate)
            throws IOException {
        CompletableFuture<Throwable> done = new CompletableFuture<>();
        try {
            target.execute(
                    () -> {
                        // BUG-124: Arm absolute request deadline before handler reads body.
                        ScheduledFuture<?> timer =
                                (deadlineScheduler != null && deadlineMs > 0L)
                                        ? deadlineScheduler.schedule(
                                                () -> safeClose(ex),
                                                deadlineMs,
                                                TimeUnit.MILLISECONDS)
                                        : null;
                        try {
                            delegate.handle(ex);
                            done.complete(null);
                        } catch (Throwable t) {
                            safeClose(ex);
                            done.complete(t);
                        } finally {
                            if (timer != null) {
                                timer.cancel(false);
                            }
                        }
                    });
        } catch (RejectedExecutionException rejected) {
            writeOverloaded(ex);
            return;
        }
        try {
            Throwable failure = done.get();
            if (failure instanceof IOException ioe) {
                throw ioe;
            }
            if (failure instanceof RuntimeException re) {
                throw re;
            }
            if (failure instanceof Error err) {
                throw err;
            }
            if (failure != null) {
                throw new IOException(failure);
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            safeClose(ex);
        } catch (ExecutionException ee) {
            safeClose(ex);
            throw new IOException(ee.getCause());
        }
    }

    private static void writeOverloaded(HttpExchange ex) {
        try {
            byte[] bytes = "{\"ok\":false,\"code\":\"OVERLOADED\"}".getBytes(StandardCharsets.UTF_8);
            Headers rsp = ex.getResponseHeaders();
            rsp.set("Content-Type", "application/json; charset=utf-8");
            rsp.set("Cache-Control", "no-store");
            rsp.set("Retry-After", "2");
            if ("HEAD".equalsIgnoreCase(ex.getRequestMethod())) {
                rsp.set("Content-Length", Integer.toString(bytes.length));
                ex.sendResponseHeaders(503, -1);
                return;
            }
            ex.sendResponseHeaders(503, bytes.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(bytes);
            }
        } catch (IOException ignored) {
            // Client disconnected before 503 could be written.
        } finally {
            safeClose(ex);
        }
    }

    private static void jukeboxIsolated(HttpExchange ex) throws IOException {
        try {
            byte[] bytes =
                    "{\"ok\":false,\"code\":\"JUKEBOX_PATH_ISOLATED\"}"
                            .getBytes(StandardCharsets.UTF_8);
            Headers rsp = ex.getResponseHeaders();
            JukeboxMediaHandler.applySecurityHeaders(rsp);
            rsp.set("Content-Type", "application/json; charset=utf-8");
            if ("HEAD".equalsIgnoreCase(ex.getRequestMethod())) {
                rsp.set("Content-Length", Integer.toString(bytes.length));
                ex.sendResponseHeaders(404, -1);
                return;
            }
            ex.sendResponseHeaders(404, bytes.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(bytes);
            }
        } finally {
            safeClose(ex);
        }
    }

    private static void safeClose(HttpExchange ex) {
        try {
            ex.close();
        } catch (Exception ignored) {
        }
    }

    private static byte[] readLimited(InputStream in, int limitPlusOne) throws IOException {
        byte[] buf = in.readNBytes(limitPlusOne);
        return buf;
    }

    private static String readSmallJson(HttpExchange ex) throws IOException {
        byte[] raw = ex.getRequestBody().readNBytes(8193);
        if (raw.length > 8192) {
            return "";
        }
        return new String(raw, StandardCharsets.UTF_8);
    }

    /** Returns null when the body is over 8 KiB, so callers can return 413. */
    private static String readSmallJsonOrNull(HttpExchange ex) throws IOException {
        byte[] raw = ex.getRequestBody().readNBytes(8193);
        if (raw.length > 8192) {
            return null;
        }
        return new String(raw, StandardCharsets.UTF_8);
    }

    /**
     * Extracts the trusted transport remote IP for {@code /packs/} admission control (JB-39).
     * Untrusted forwarding headers such as {@code X-Forwarded-For} are deliberately ignored.
     */
    static String packClientKey(HttpExchange ex) {
        if (ex == null) {
            return "unknown";
        }
        InetSocketAddress remote = ex.getRemoteAddress();
        if (remote == null) {
            return "unknown";
        }
        InetAddress addr = remote.getAddress();
        if (addr != null) {
            String host = addr.getHostAddress();
            if (host != null && !host.isBlank()) {
                return host;
            }
        }
        String hostString = remote.getHostString();
        return (hostString == null || hostString.isBlank()) ? "unknown" : hostString;
    }

    /**
     * Opens a pack {@code .zip} file strictly under {@code root} without following symlinks or
     * Windows NTFS junctions (JB-34).
     */
    static JukeboxMediaHandler.OpenOutcome openSafePackFile(Path root, String name) {
        if (name == null
                || name.isBlank()
                || name.contains("/")
                || name.contains("\\")
                || name.startsWith(".")
                || !name.matches("[A-Za-z0-9._-]+\\.zip")) {
            return JukeboxMediaHandler.OpenOutcome.fail(404, "NOT_FOUND");
        }
        return JukeboxMediaHandler.openSafeRegularFile(root, List.of(name), "application/zip");
    }

    /**
     * Channel-free existence check for a pack name, with the same root-containment and
     * symlink/junction rejection as {@link #openSafePackFile}: the root and leaf must be
     * real (non-link) directory/regular-file respectively under NOFOLLOW attributes, and
     * the leaf's real path must equal its expected path inside the resolved root. This
     * only reads metadata; the authoritative open still happens after stream admission,
     * which also closes the probe-to-open TOCTOU gap (a vanished file then yields 404).
     */
    static boolean packExistsWithoutOpening(Path root, String name) {
        if (root == null
                || name == null
                || name.isBlank()
                || name.contains("/")
                || name.contains("\\")
                || name.startsWith(".")
                || !name.matches("[A-Za-z0-9._-]+\\.zip")
                || !JukeboxMediaHandler.isSafeSingleSegment(name)) {
            return false;
        }
        try {
            Path rootNormalized = root.toAbsolutePath().normalize();
            if (!Files.exists(rootNormalized, LinkOption.NOFOLLOW_LINKS)
                    || Files.isSymbolicLink(rootNormalized)) {
                return false;
            }
            BasicFileAttributes rootLinkAttrs =
                    Files.readAttributes(
                            rootNormalized, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!rootLinkAttrs.isDirectory()
                    || rootLinkAttrs.isSymbolicLink()
                    || rootLinkAttrs.isOther()) {
                return false;
            }
            Path rootReal = rootNormalized.toRealPath();
            BasicFileAttributes rootRealAttrs =
                    Files.readAttributes(
                            rootReal, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!rootRealAttrs.isDirectory()
                    || rootRealAttrs.isSymbolicLink()
                    || rootRealAttrs.isOther()
                    || !JukeboxMediaHandler.fileKeysCompatible(
                            rootLinkAttrs.fileKey(), rootRealAttrs.fileKey())) {
                return false;
            }
            Path leaf = rootReal.resolve(name);
            if (!Files.exists(leaf, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(leaf)) {
                return false;
            }
            BasicFileAttributes leafAttrs =
                    Files.readAttributes(leaf, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!leafAttrs.isRegularFile()
                    || leafAttrs.isSymbolicLink()
                    || leafAttrs.isOther()) {
                return false;
            }
            Path leafReal = leaf.toRealPath();
            return leafReal.equals(leaf) && leafReal.startsWith(rootReal);
        } catch (IOException | RuntimeException ignored) {
            return false;
        }
    }

    /** Public read-only resource packs (currently the Discord soundboard pack). */
    private static void servePack(
            HttpExchange ex,
            Path root,
            PackAdmission packAdmission,
            ScheduledExecutorService deadlineScheduler,
            long packDeadlineMs)
            throws IOException {
        try {
            if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
                writeJson(ex, 405, "{\"ok\":false,\"code\":\"METHOD\"}");
                return;
            }
            String path = ex.getRequestURI().getPath();
            String prefix = "/packs/";
            if (path == null || !path.startsWith(prefix)) {
                writeJson(ex, 404, "{\"ok\":false,\"code\":\"NOT_FOUND\"}");
                return;
            }
            String name = path.substring(prefix.length());
            if (name.isBlank()
                    || name.contains("/")
                    || name.contains("\\")
                    || name.startsWith(".")
                    || !name.matches("[A-Za-z0-9._-]+\\.zip")) {
                writeJson(ex, 404, "{\"ok\":false,\"code\":\"NOT_FOUND\"}");
                return;
            }
            String clientKey = packClientKey(ex);
            // Channel-free existence check first: missing packs consume only the separate
            // probe budget (429 past it) and never the stream budget, so bogus names cannot
            // block a valid pack (security-smoke). Existing packs then go through stream
            // admission before any channel is opened (429 leaves the file untouched), and
            // only ALLOWED requests re-resolve/open via openSafePackFile (404 if vanished).
            if (!packExistsWithoutOpening(root, name)) {
                if (!packAdmission.tryProbe(clientKey)) {
                    ex.getResponseHeaders().set("Retry-After", "1");
                    writeJson(ex, 429, "{\"ok\":false,\"code\":\"RATE_LIMIT\"}");
                    return;
                }
                writeJson(ex, 404, "{\"ok\":false,\"code\":\"NOT_FOUND\"}");
                return;
            }
            PackAdmission.Decision decision = packAdmission.tryAcquire(clientKey);
            if (decision != PackAdmission.Decision.ALLOWED) {
                ex.getResponseHeaders().set("Retry-After", "1");
                switch (decision) {
                    case RATE_LIMIT -> writeJson(ex, 429, "{\"ok\":false,\"code\":\"RATE_LIMIT\"}");
                    case CLIENT_BUSY -> writeJson(ex, 429, "{\"ok\":false,\"code\":\"CLIENT_BUSY\"}");
                    case GLOBAL_BUSY -> writeJson(ex, 429, "{\"ok\":false,\"code\":\"BUSY\"}");
                    case ALLOWED -> {
                        // Unreachable: handled by the outer check.
                    }
                }
                return;
            }
            try {
                JukeboxMediaHandler.OpenOutcome opened = openSafePackFile(root, name);
                if (opened.status() != 200) {
                    writeJson(ex, 404, "{\"ok\":false,\"code\":\"NOT_FOUND\"}");
                    return;
                }
                try (FileChannel channel = opened.channel()) {
                    long size = channel.size();
                    if (size <= 0L || size > 64L * 1024L * 1024L) {
                        writeJson(ex, 413, "{\"ok\":false,\"code\":\"PACK_TOO_LARGE\"}");
                        return;
                    }
                    long startWallMs = System.currentTimeMillis();
                    long deadlineNanos =
                            System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(packDeadlineMs);
                    Object closeLock = new Object();
                    AtomicBoolean completed = new AtomicBoolean(false);
                    AtomicBoolean timedOut = new AtomicBoolean(false);
                    ScheduledFuture<?> watchdog =
                            deadlineScheduler.schedule(
                                    () -> {
                                        synchronized (closeLock) {
                                            if (completed.get()) {
                                                return;
                                            }
                                            timedOut.set(true);
                                            try {
                                                channel.close();
                                            } catch (Exception ignored) {
                                            }
                                            safeClose(ex);
                                        }
                                    },
                                    packDeadlineMs,
                                    TimeUnit.MILLISECONDS);
                    try {
                        Runnable hook = packAdmission.beforeStreamHook();
                        if (hook != null) {
                            hook.run();
                        }
                        if (JukeboxMediaHandler.isDeadlineExceeded(
                                timedOut,
                                deadlineNanos,
                                startWallMs,
                                packDeadlineMs,
                                System::currentTimeMillis)) {
                            synchronized (closeLock) {
                                timedOut.set(true);
                                safeClose(ex);
                            }
                            return;
                        }
                        ex.getResponseHeaders().set("Content-Type", "application/zip");
                        ex.getResponseHeaders().set("Cache-Control", "no-store");
                        ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
                        ex.sendResponseHeaders(200, size);
                        JukeboxMediaHandler.streamRangeWithDeadline(
                                ex,
                                channel,
                                0L,
                                size,
                                deadlineNanos,
                                startWallMs,
                                packDeadlineMs,
                                System::currentTimeMillis,
                                timedOut,
                                closeLock,
                                null);
                    } finally {
                        synchronized (closeLock) {
                            completed.set(true);
                        }
                        watchdog.cancel(false);
                    }
                } catch (IOException ioe) {
                    // Client disconnect or deadline abort: swallow cleanly so channel/permits release.
                }
            } finally {
                packAdmission.release(clientKey);
            }
        } finally {
            safeClose(ex);
        }
    }

    static Optional<String> validateEmojiFixtureDir(boolean production, Path emojiFixtureDir) {
        if (production && emojiFixtureDir != null) {
            return Optional.of("--emoji-fixture-dir is not allowed with --production");
        }
        return Optional.empty();
    }

    private static void writeEmojiReply(HttpExchange ex, EmojiProxyService.EmojiReply reply)
            throws IOException {
        if (reply.contentType() != null) {
            ex.getResponseHeaders().set("Content-Type", reply.contentType());
        }
        if (reply.etag() != null) {
            ex.getResponseHeaders().set("ETag", reply.etag());
        }
        ex.getResponseHeaders().set("Cache-Control", reply.cacheControl());
        if (reply.status() == 304) {
            ex.sendResponseHeaders(304, -1);
            return;
        }
        ex.sendResponseHeaders(reply.status(), reply.body().length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(reply.body());
        }
    }

    static HttpHandler createViewHandler(
            TokenService tokens, AssetStore assets, String deploymentId) {
        return ex -> {
            Headers rsp = ex.getResponseHeaders();
            applyViewSecurityHeaders(rsp);
            if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
                writeJson(ex, 405, "{\"ok\":false,\"code\":\"METHOD\"}");
                return;
            }
            String path = ex.getRequestURI().getPath();
            String[] parts = path == null ? new String[0] : path.split("/", -1);
            if (parts.length != 4 || !"v1".equals(parts[1]) || !"view".equals(parts[2]) || parts[3].isBlank()) {
                writeJson(ex, 404, "{\"ok\":false,\"code\":\"NOT_FOUND\"}");
                return;
            }
            String token = extractSingleQueryParam(ex.getRequestURI().getRawQuery(), "t");
            GatewayActions.Reply reply =
                    GatewayActions.viewBytes(tokens, assets, deploymentId, parts[3], token);
            writeReply(ex, reply);
        };
    }

    static void applyViewSecurityHeaders(Headers rsp) {
        rsp.set("Referrer-Policy", "no-referrer");
        rsp.set("Cache-Control", "private, no-store");
        rsp.set("X-Content-Type-Options", "nosniff");
        rsp.set("Content-Security-Policy", "default-src 'none'; sandbox");
    }

    static String extractSingleQueryParam(String rawQuery, String key) {
        if (rawQuery == null || rawQuery.isBlank() || key == null || key.isEmpty()) {
            return null;
        }
        String found = null;
        for (String pair : rawQuery.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String rawName = eq >= 0 ? pair.substring(0, eq) : pair;
            String name;
            try {
                name = URLDecoder.decode(rawName, StandardCharsets.UTF_8);
            } catch (IllegalArgumentException ex) {
                return null;
            }
            if (!key.equals(name)) {
                continue;
            }
            if (found != null || eq < 0) {
                return null;
            }
            try {
                found = URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
            } catch (IllegalArgumentException ex) {
                return null;
            }
        }
        return found;
    }

    private static void writeReply(HttpExchange ex, GatewayActions.Reply reply) throws IOException {
        Headers rsp = ex.getResponseHeaders();
        rsp.set("Content-Type", reply.contentType());
        if (!rsp.containsKey("Cache-Control")) {
            rsp.set("Cache-Control", "no-store");
        }
        ex.sendResponseHeaders(reply.status(), reply.body().length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(reply.body());
        }
    }

    private static void writeJson(HttpExchange ex, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        Headers rsp = ex.getResponseHeaders();
        rsp.set("Content-Type", "application/json; charset=utf-8");
        if (!rsp.containsKey("Cache-Control")) {
            rsp.set("Cache-Control", "no-store");
        }
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static String escape(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    /** Constant-time comparison for the shared control secret. */
    private static boolean secretMatches(String supplied, String expected) {
        if (supplied == null || expected == null) {
            return false;
        }
        return MessageDigest.isEqual(
                supplied.getBytes(StandardCharsets.UTF_8),
                expected.getBytes(StandardCharsets.UTF_8));
    }
}
