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
import java.nio.file.Path;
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
            Path blocksRoot) {
        public ServerConfig {
            if (jukeboxStreamDeadlineMs <= 0L) {
                throw new IllegalArgumentException("jukeboxStreamDeadlineMs must be positive");
            }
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
                    assetRoot == null ? null : assetRoot.resolve("blocks"));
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
                    blocksRoot);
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
                    blocksRoot);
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
                    blocksRoot);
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
                    blocksRoot);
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
                    blocksRoot);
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
            this.clientRateGate = new TokenRateGate(rateMaxPerWindow, rateWindowMs);
            this.maxActivePerClient = Math.max(1, maxActivePerClient);
            this.maxActiveGlobal = Math.max(1, maxActiveGlobal);
            this.globalGate = new Semaphore(this.maxActiveGlobal, true);
            this.nowMillis = Objects.requireNonNull(nowMillis, "nowMillis");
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
                BlockTextureStore blockTextureStore) {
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
        }

        public int port() {
            return server.getAddress().getPort();
        }

        public String baseUrl() {
            return "http://127.0.0.1:" + port();
        }

        public boolean jukeboxEnabled() {
            return jukeboxHandler != null;
        }

        JukeboxMediaHandler jukeboxHandler() {
            return jukeboxHandler;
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
            dispatchExecutor.shutdownNow();
        }
    }

    public static void main(String[] args) throws Exception {
        int port = 8787;
        String inlineSecret = null;
        Path secretFile = null;
        boolean production = false;
        String deploymentId = "deploy-s3-paper-26.2-87";
        long ttl = 120;
        long assetTtl = 3600;
        int maxBytes = InspectService.DEFAULT_MAX_BYTES;
        long maxTotalBytes = 256L * 1024L * 1024L;
        long maxSubjectBytes = 32L * 1024L * 1024L;
        boolean allowAnonymousToken = false;
        boolean allowDevSecret = false;
        Path packRoot = Path.of("packs");
        Path emojiFixtureDir = null;
        Path jukeboxRoot = null;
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
                case "--max-bytes" -> maxBytes = Integer.parseInt(args[++i]);
                case "--max-total-bytes" -> maxTotalBytes = Long.parseLong(args[++i]);
                case "--max-subject-bytes" -> maxSubjectBytes = Long.parseLong(args[++i]);
                case "--allow-anonymous-token" -> allowAnonymousToken = true;
                case "--allow-dev-secret" -> allowDevSecret = true;
                case "--pack-root" -> packRoot = Path.of(args[++i]);
                case "--emoji-fixture-dir" -> emojiFixtureDir = Path.of(args[++i]);
                case "--jukebox-root" -> jukeboxRoot = Path.of(args[++i]);
                case "--blocks-root" -> blocksRoot = Path.of(args[++i]);
                case "--jukebox-stream-deadline-ms" ->
                        jukeboxStreamDeadlineMs = Long.parseLong(args[++i]);
                case "--discord-webhook-url" -> webhookUrl = args[++i];
                case "--discord-webhook-file" -> webhookFile = Path.of(args[++i]);
                default -> throw new IllegalArgumentException("unknown arg");
            }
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
                        emojiFixtureDir);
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
                        + " discord="
                        + discord.enabled()
                        + " jukebox="
                        + running.jukeboxEnabled()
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
        JukeboxMediaHandler jukeboxHandler =
                customJukeboxHandler != null
                        ? customJukeboxHandler
                        : (config.jukeboxRoot() != null
                                ? new JukeboxMediaHandler(
                                        config.jukeboxRoot(),
                                        controlSecret,
                                        deploymentId,
                                        config.jukeboxStreamDeadlineMs(),
                                        deadlineScheduler)
                                : null);
        final boolean jukeboxEnabled = jukeboxHandler != null;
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
                                                + ",\"assetTtlSec\":"
                                                + assets.assetTtlSeconds()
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
                    int status = result.ok() ? 200 : 400;
                    writeJson(
                            ex,
                            status,
                            "{\"ok\":"
                                    + result.ok()
                                    + ",\"code\":\""
                                    + result.code()
                                    + "\",\"detail\":\""
                                    + escape(result.detail())
                                    + "\"}");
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
                            if (Long.parseLong(length) > maxBody) {
                                writeJson(ex, 413, "{\"ok\":false,\"code\":\"OVERSIZED\"}");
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
                        int status = "OVERSIZED".equals(result.code()) ? 413 : 400;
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
                    String mime = result.detail().split(" ", 2)[0];
                    try {
                        AssetStore.AssetMeta meta = assets.put(raw, mime, claims.subject());
                        writeJson(
                                ex,
                                200,
                                "{\"ok\":true,\"assetId\":\""
                                        + meta.assetId()
                                        + "\",\"mime\":\""
                                        + meta.mime()
                                        + "\",\"bytes\":"
                                        + meta.bytes()
                                        + ",\"expires\":"
                                        + meta.expiresEpochSec()
                                        + "}");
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
                    try {
                        DiscordWebhookPoster.Result posted =
                                discord.post(
                                        bytes.get(),
                                        filename,
                                        meta.get().mime(),
                                        caption == null
                                                ? ("Fugu upload assetId=" + assetId)
                                                : caption);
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
                        writeJson(
                                ex,
                                200,
                                "{\"ok\":true,\"assetId\":\""
                                        + assetId
                                        + "\",\"messageUrl\":\""
                                        + escape(msg)
                                        + "\",\"attachmentUrl\":\""
                                        + escape(att)
                                        + "\"}");
                    } catch (IOException ioe) {
                        writeJson(
                                ex,
                                502,
                                "{\"ok\":false,\"code\":\"DISCORD_IO\",\"detail\":\""
                                        + escape(ioe.getMessage())
                                        + "\"}");
                    }
                }));
        HttpHandler jukeboxEndpoint =
                jukeboxHandler != null ? jukeboxHandler : MediaGatewayMain::jukeboxDisabled;
        server.createContext("/v1/jukebox/", routed(jukeboxStreamExecutor, jukeboxEndpoint));
        server.createContext(
                "/v1/blocks/textures/",
                routed(
                        blockTextureExecutor,
                        deadlineScheduler,
                        DEFAULT_BLOCK_TEXTURE_DEADLINE_MS,
                        blockTextureHandler));
        server.setExecutor(dispatchExecutor);
        server.start();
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
                blockTextureStore);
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

    private static void jukeboxDisabled(HttpExchange ex) throws IOException {
        try {
            byte[] bytes =
                    "{\"ok\":false,\"code\":\"JUKEBOX_DISABLED\"}".getBytes(StandardCharsets.UTF_8);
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
            PackAdmission.Decision decision = packAdmission.tryAcquire(clientKey);
            switch (decision) {
                case RATE_LIMIT -> {
                    ex.getResponseHeaders().set("Retry-After", "1");
                    writeJson(ex, 429, "{\"ok\":false,\"code\":\"RATE_LIMIT\"}");
                    return;
                }
                case CLIENT_BUSY -> {
                    ex.getResponseHeaders().set("Retry-After", "1");
                    writeJson(ex, 429, "{\"ok\":false,\"code\":\"CLIENT_BUSY\"}");
                    return;
                }
                case GLOBAL_BUSY -> {
                    ex.getResponseHeaders().set("Retry-After", "1");
                    writeJson(ex, 429, "{\"ok\":false,\"code\":\"BUSY\"}");
                    return;
                }
                case ALLOWED -> {
                    // Proceed below.
                }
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
