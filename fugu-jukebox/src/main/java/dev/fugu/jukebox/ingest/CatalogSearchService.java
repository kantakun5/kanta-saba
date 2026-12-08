package dev.fugu.jukebox.ingest;

import dev.fugu.jukebox.config.JukeboxConfig;
import dev.fugu.jukebox.core.ingest.CatalogSearchModels;
import dev.fugu.jukebox.core.ingest.CatalogSearchModels.CatalogSearchItem;
import dev.fugu.jukebox.core.ingest.CatalogSearchModels.SearchSource;
import dev.fugu.jukebox.core.security.SafeEgressProxy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.logging.Logger;

/**
 * Bounded, SSRF-hardened in-game catalog search service (B-203).
 * Supports Apple Music / iTunes public catalog search (via SafeEgressProxy + ExternalMetadataResolver)
 * and YouTube flat search (via SafeEgressProxy + yt-dlp --flat-playlist ytsearchN:).
 * Never handles or receives user OAuth tokens.
 */
public final class CatalogSearchService implements AutoCloseable {
    public static final int DEFAULT_LIMIT = 8;
    public static final int MAX_LIMIT = 10;
    public static final long SEARCH_TIMEOUT_MS = 15_000L;
    public static final int RATE_LIMIT_PER_MIN = 10;
    private static final long RATE_WINDOW_MS = 60_000L;
    private static final int STDOUT_CAP_BYTES = 2 * 1024 * 1024;
    private static final int WORKER_THREADS = 2;
    private static final int QUEUE_CAPACITY = 16;

    public record SearchResponse(
            boolean ok,
            SearchSource source,
            String query,
            List<CatalogSearchItem> items,
            String error
    ) {
        public SearchResponse {
            source = source == null ? SearchSource.APPLE : source;
            query = query == null ? "" : query;
            items = items == null ? List.of() : List.copyOf(items);
            error = error == null ? "" : error;
        }

        public static SearchResponse ok(SearchSource source, String query, List<CatalogSearchItem> items) {
            return new SearchResponse(true, source, query, items, "");
        }

        public static SearchResponse fail(SearchSource source, String query, String error) {
            return new SearchResponse(false, source, query, List.of(), error);
        }
    }

    @FunctionalInterface
    interface YouTubeSearchRunner {
        String runFlatSearch(
                String sanitizedQuery,
                int limit,
                long deadlineMs,
                ProcessTreeRunner.CancellationToken cancelToken
        ) throws IOException;
    }

    private final JukeboxConfig config;
    private final ExternalMetadataResolver metadataResolver;
    private final YouTubeSearchRunner youtubeRunner;
    private final Logger logger;
    private final ExecutorService executor;
    private final AtomicInteger threadCounter = new AtomicInteger(1);
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final Set<ProcessTreeRunner.CancellationToken> activeTokens = ConcurrentHashMap.newKeySet();
    private final ConcurrentHashMap<UUID, Set<ProcessTreeRunner.CancellationToken>> playerTokens = new ConcurrentHashMap<>();
    private final Map<UUID, Deque<Long>> rateBuckets = new HashMap<>();

    public CatalogSearchService(
            JukeboxConfig config,
            ExternalMetadataResolver metadataResolver,
            SafeEgressProxy egressProxy,
            Path workDir,
            Logger logger
    ) {
        this(
                config,
                metadataResolver,
                (query, limit, deadlineMs, cancelToken) ->
                        runYtDlpFlatSearch(config, egressProxy, workDir, query, limit, deadlineMs, cancelToken),
                logger
        );
    }

    CatalogSearchService(
            JukeboxConfig config,
            ExternalMetadataResolver metadataResolver,
            YouTubeSearchRunner youtubeRunner,
            Logger logger
    ) {
        this.config = Objects.requireNonNull(config, "config");
        this.metadataResolver = Objects.requireNonNull(metadataResolver, "metadataResolver");
        this.youtubeRunner = Objects.requireNonNull(youtubeRunner, "youtubeRunner");
        this.logger = logger;
        this.executor = new ThreadPoolExecutor(
                WORKER_THREADS,
                WORKER_THREADS,
                30L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(QUEUE_CAPACITY),
                r -> {
                    Thread t = new Thread(r, "fugu-jb-search-" + threadCounter.getAndIncrement());
                    t.setDaemon(true);
                    return t;
                },
                new ThreadPoolExecutor.AbortPolicy()
        );
    }

    public void searchAsync(
            UUID playerUuid,
            SearchSource source,
            String rawQuery,
            int limit,
            Consumer<SearchResponse> callback
    ) {
        Objects.requireNonNull(callback, "callback");
        SearchSource effectiveSource = source == null ? SearchSource.APPLE : source;
        String cleanQuery = CatalogSearchModels.sanitizeSearchQuery(rawQuery);
        if (closed.get()) {
            callback.accept(SearchResponse.fail(effectiveSource, cleanQuery, "検索サービスは停止中です"));
            return;
        }
        if (cleanQuery.isEmpty()) {
            callback.accept(SearchResponse.fail(effectiveSource, "", "検索キーワードを入力してください"));
            return;
        }
        if (effectiveSource == SearchSource.SPOTIFY) {
            callback.accept(SearchResponse.fail(
                    effectiveSource, cleanQuery, "Spotify 検索はクライアントの Spotify 連携で利用できます"
            ));
            return;
        }
        if (playerUuid != null && !tryConsumeRateLimit(playerUuid, System.currentTimeMillis())) {
            callback.accept(SearchResponse.fail(
                    effectiveSource, cleanQuery, "検索回数が多すぎます。少し待ってから再試行してください"
            ));
            return;
        }
        int cap = Math.max(1, Math.min(MAX_LIMIT, limit <= 0 ? DEFAULT_LIMIT : limit));
        ProcessTreeRunner.CancellationToken cancelToken = new ProcessTreeRunner.CancellationToken();
        activeTokens.add(cancelToken);
        if (playerUuid != null) {
            playerTokens.computeIfAbsent(playerUuid, k -> ConcurrentHashMap.newKeySet()).add(cancelToken);
        }
        try {
            executor.execute(() -> {
                SearchResponse resp;
                try {
                    resp = executeSearch(effectiveSource, cleanQuery, cap, cancelToken);
                } catch (Exception ex) {
                    if (logger != null) {
                        logger.warning("jukebox catalog search failed source=" + effectiveSource
                                + " err=" + ex.getClass().getSimpleName());
                    }
                    resp = SearchResponse.fail(effectiveSource, cleanQuery, "検索中にエラーが発生しました");
                } finally {
                    untrackToken(playerUuid, cancelToken);
                }
                if (!closed.get() && !cancelToken.isCancelled()) {
                    try {
                        callback.accept(resp);
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (RejectedExecutionException overflow) {
            untrackToken(playerUuid, cancelToken);
            if (!closed.get()) {
                callback.accept(SearchResponse.fail(
                        effectiveSource, cleanQuery, "検索が混雑しています。少し待ってから再試行してください"
                ));
            }
        }
    }

    SearchResponse executeSearch(
            SearchSource source,
            String sanitizedQuery,
            int limit,
            ProcessTreeRunner.CancellationToken cancelToken
    ) {
        long deadlineMs = System.currentTimeMillis() + SEARCH_TIMEOUT_MS;
        try {
            if (source == SearchSource.APPLE) {
                String json = metadataResolver.fetchItunesSearchJson(
                        sanitizedQuery, "JP", limit, deadlineMs, cancelToken
                );
                if (cancelToken.isCancelled()) {
                    return SearchResponse.fail(source, sanitizedQuery, "検索がキャンセルされました");
                }
                if (json == null || json.isBlank()) {
                    return SearchResponse.fail(source, sanitizedQuery, "Apple カタログに接続できませんでした");
                }
                List<CatalogSearchItem> items = CatalogSearchModels.parseItunesSearchJson(json, limit);
                return SearchResponse.ok(source, sanitizedQuery, items);
            }
            if (source == SearchSource.YOUTUBE) {
                String ndjson = youtubeRunner.runFlatSearch(sanitizedQuery, limit, deadlineMs, cancelToken);
                if (cancelToken.isCancelled()) {
                    return SearchResponse.fail(source, sanitizedQuery, "検索がキャンセルされました");
                }
                if (ndjson == null || ndjson.isBlank()) {
                    return SearchResponse.fail(source, sanitizedQuery, "YouTube 検索結果を取得できませんでした");
                }
                List<CatalogSearchItem> items = CatalogSearchModels.parseYouTubeFlatSearchNdjson(
                        ndjson, limit, config.maxDurationSeconds()
                );
                return SearchResponse.ok(source, sanitizedQuery, items);
            }
            return SearchResponse.fail(source, sanitizedQuery, "未対応の検索ソースです");
        } catch (YtDlpIngestService.IngestTimeoutException tex) {
            return SearchResponse.fail(source, sanitizedQuery, "検索がタイムアウトしました");
        } catch (IOException ex) {
            return SearchResponse.fail(source, sanitizedQuery, "検索の通信に失敗しました");
        }
    }

    private static String runYtDlpFlatSearch(
            JukeboxConfig config,
            SafeEgressProxy egressProxy,
            Path workDir,
            String sanitizedQuery,
            int limit,
            long deadlineMs,
            ProcessTreeRunner.CancellationToken cancelToken
    ) throws IOException {
        Files.createDirectories(workDir);
        long remMs = Math.max(1000L, deadlineMs - System.currentTimeMillis());
        List<String> args = IngestPolicy.buildMultiSearchMetadataArgs(
                config.ytDlpPath(),
                egressProxy.getProxyUrl(),
                sanitizedQuery,
                limit
        );
        ProcessTreeRunner.ProcessResult res = ProcessTreeRunner.run(
                args, workDir, Duration.ofMillis(remMs), cancelToken, STDOUT_CAP_BYTES
        );
        if (res.timedOut()) {
            throw new YtDlpIngestService.IngestTimeoutException("YouTube catalog search timed out");
        }
        return res.success() ? res.stdout() : null;
    }

    private void untrackToken(UUID playerUuid, ProcessTreeRunner.CancellationToken token) {
        activeTokens.remove(token);
        if (playerUuid != null) {
            playerTokens.computeIfPresent(playerUuid, (k, set) -> {
                set.remove(token);
                return set.isEmpty() ? null : set;
            });
        }
    }

    public void cancelPlayerSearches(UUID playerUuid) {
        if (playerUuid == null) {
            return;
        }
        Set<ProcessTreeRunner.CancellationToken> toks = playerTokens.remove(playerUuid);
        if (toks != null) {
            for (ProcessTreeRunner.CancellationToken tok : toks) {
                tok.cancel();
                activeTokens.remove(tok);
            }
        }
    }

    private synchronized boolean tryConsumeRateLimit(UUID playerUuid, long nowMs) {
        long cutoff = nowMs - RATE_WINDOW_MS;
        pruneExpiredRateBucketsLocked(cutoff);
        Deque<Long> q = rateBuckets.computeIfAbsent(playerUuid, k -> new ArrayDeque<>());
        if (q.size() >= RATE_LIMIT_PER_MIN) {
            return false;
        }
        q.addLast(nowMs);
        return true;
    }

    private void pruneExpiredRateBucketsLocked(long cutoff) {
        rateBuckets.entrySet().removeIf(entry -> {
            Deque<Long> dq = entry.getValue();
            while (!dq.isEmpty() && dq.peekFirst() <= cutoff) {
                dq.removeFirst();
            }
            return dq.isEmpty();
        });
    }

    /**
     * Cancels in-flight search subprocesses for the disconnecting player while preserving
     * unexpired rate-limit timestamps so disconnect/reconnect cannot bypass the per-minute cap.
     */
    public void clearPlayer(UUID playerUuid) {
        cancelPlayerSearches(playerUuid);
        synchronized (this) {
            pruneExpiredRateBucketsLocked(System.currentTimeMillis() - RATE_WINDOW_MS);
        }
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        for (ProcessTreeRunner.CancellationToken tok : activeTokens) {
            tok.cancel();
        }
        activeTokens.clear();
        playerTokens.clear();
        executor.shutdownNow();
        try {
            executor.awaitTermination(3L, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
