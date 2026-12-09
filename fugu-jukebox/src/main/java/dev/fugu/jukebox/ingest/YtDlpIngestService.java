package dev.fugu.jukebox.ingest;

import dev.fugu.jukebox.config.JukeboxConfig;
import dev.fugu.jukebox.core.ingest.CatalogSearchModels;
import dev.fugu.jukebox.core.ingest.ExternalMusicUrlParser;
import dev.fugu.jukebox.core.model.Album;
import dev.fugu.jukebox.core.model.TrackMeta;
import dev.fugu.jukebox.core.security.SafeEgressProxy;
import dev.fugu.jukebox.core.viz.ServerFftAnalyzer;
import dev.fugu.jukebox.core.viz.VizFile;
import dev.fugu.jukebox.cover.CoverArtService;
import dev.fugu.jukebox.store.LibraryStore;
import dev.fugu.jukebox.store.QuotaManager;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

/**
 * Hardened yt-dlp + ffmpeg ingest pipeline (JB-01 / JB-03 / JB-16 / JB-20 / JB-21 / JB-22).
 * - Runs all yt-dlp network egress through a loopback SafeEgressProxy
 * - Rejects missing/zero/negative metadata duration unless bounded probe establishes 0 < d <= maxDuration
 * - Re-validates decoded duration before publishing
 * - Enforces ONE aggregate remaining-byte budget across all playlist entries and artifacts
 * - Writes outputs through QuotaManager.wrapCountedStream and publishes atomically with rollback on failure
 * - Explicitly releases all queued/unstarted job reservations on shutdown
 */
public final class YtDlpIngestService implements AutoCloseable {
    private static final int METADATA_STDOUT_CAP = 2 * 1024 * 1024;

    public static final class IngestTimeoutException extends IOException {
        public IngestTimeoutException(String message) {
            super(message);
        }
    }

    @FunctionalInterface
    public interface StatusCallback {
        void onStatus(UUID playerUuid, String jobId, String state, String message, String trackTitle);
    }

    @FunctionalInterface
    public interface CompletionCallback {
        void onCompleted(UUID playerUuid, List<TrackMeta> tracks, Album createdAlbumOrNull);
    }

    @FunctionalInterface
    public interface DetailedCompletionCallback {
        void onCompleted(
                UUID playerUuid,
                List<TrackMeta> tracks,
                Album createdAlbumOrNull,
                boolean autoPlay,
                UUID instanceIdOrNull
        );
    }

    public record SubmitResult(boolean accepted, String jobId, String error) {
        public static SubmitResult ok(String jobId) { return new SubmitResult(true, jobId, ""); }
        public static SubmitResult fail(String error) { return new SubmitResult(false, "", error); }
    }

    record ParsedEntry(
            String url,
            String title,
            String artist,
            long durationMs,
            String sourceKey,
            List<CoverArtService.ThumbnailInfo> thumbnails,
            String fallbackThumbUrl,
            String playlistTitle
    ) {
    }

    record PublishRecord(TrackMeta track, long newDiskBytes, List<Path> newlyCreatedFiles) {
    }

    private static final class ActiveJob {
        final String jobId;
        final UUID ownerUuid;
        final long queuedAtMs;
        final long reservedBytes;
        final ProcessTreeRunner.CancellationToken cancelToken = new ProcessTreeRunner.CancellationToken();
        final AtomicBoolean finalized = new AtomicBoolean(false);

        ActiveJob(String jobId, UUID ownerUuid, long queuedAtMs, long reservedBytes) {
            this.jobId = jobId;
            this.ownerUuid = ownerUuid;
            this.queuedAtMs = queuedAtMs;
            this.reservedBytes = reservedBytes;
        }
    }

    private final class JobTask implements Runnable {
        final ActiveJob job;
        final String url;
        final boolean playlist;
        final boolean autoPlay;
        final UUID instanceIdOrNull;

        JobTask(ActiveJob job, String url, boolean playlist, boolean autoPlay, UUID instanceIdOrNull) {
            this.job = job;
            this.url = url;
            this.playlist = playlist;
            this.autoPlay = autoPlay;
            this.instanceIdOrNull = instanceIdOrNull;
        }

        @Override
        public void run() {
            runJob(job, url, playlist, autoPlay, instanceIdOrNull);
        }
    }

    private final class SearchTrackJobTask implements Runnable {
        final ActiveJob job;
        final ExternalMusicUrlParser.ResolvedTrackHint hint;
        final String sanitizedQuery;
        final boolean autoPlay;
        final UUID instanceIdOrNull;

        SearchTrackJobTask(
                ActiveJob job,
                ExternalMusicUrlParser.ResolvedTrackHint hint,
                String sanitizedQuery,
                boolean autoPlay,
                UUID instanceIdOrNull
        ) {
            this.job = job;
            this.hint = hint;
            this.sanitizedQuery = sanitizedQuery;
            this.autoPlay = autoPlay;
            this.instanceIdOrNull = instanceIdOrNull;
        }

        @Override
        public void run() {
            runSearchTrackJob(job, hint, sanitizedQuery, autoPlay, instanceIdOrNull);
        }
    }

    private final JukeboxConfig config;
    private final IngestPolicy policy;
    private final LibraryStore libraryStore;
    private final QuotaManager quotaManager;
    private final CoverArtService coverArtService;
    private final Path tempRoot;
    private final Logger logger;
    private final StatusCallback statusCallback;
    private final CompletionCallback completionCallback;
    private volatile DetailedCompletionCallback detailedCompletionCallback;

    private final SafeEgressProxy egressProxy;
    private final ExternalMetadataResolver externalMetadataResolver;
    private final ExecutorService executor;
    private final ConcurrentHashMap<String, ActiveJob> activeJobs = new ConcurrentHashMap<>();
    private final AtomicInteger threadCounter = new AtomicInteger(1);
    private final AtomicBoolean closed = new AtomicBoolean(false);

    public YtDlpIngestService(
            JukeboxConfig config,
            LibraryStore libraryStore,
            QuotaManager quotaManager,
            CoverArtService coverArtService,
            Path tempRoot,
            Logger logger,
            StatusCallback statusCallback,
            CompletionCallback completionCallback
    ) throws IOException {
        this(config, IngestPolicy.fromConfig(config), libraryStore, quotaManager, coverArtService, tempRoot, logger, statusCallback, completionCallback);
    }

    YtDlpIngestService(
            JukeboxConfig config,
            IngestPolicy policy,
            LibraryStore libraryStore,
            QuotaManager quotaManager,
            CoverArtService coverArtService,
            Path tempRoot,
            Logger logger,
            StatusCallback statusCallback,
            CompletionCallback completionCallback
    ) throws IOException {
        this(config, policy, libraryStore, quotaManager, coverArtService, tempRoot, logger, statusCallback, completionCallback, null);
    }

    YtDlpIngestService(
            JukeboxConfig config,
            IngestPolicy policy,
            LibraryStore libraryStore,
            QuotaManager quotaManager,
            CoverArtService coverArtService,
            Path tempRoot,
            Logger logger,
            StatusCallback statusCallback,
            CompletionCallback completionCallback,
            ExternalMetadataResolver externalMetadataResolverOverride
    ) throws IOException {
        this.config = Objects.requireNonNull(config, "config");
        this.policy = Objects.requireNonNull(policy, "policy");
        this.libraryStore = Objects.requireNonNull(libraryStore, "libraryStore");
        this.quotaManager = Objects.requireNonNull(quotaManager, "quotaManager");
        this.coverArtService = Objects.requireNonNull(coverArtService, "coverArtService");
        this.tempRoot = Objects.requireNonNull(tempRoot, "tempRoot").toAbsolutePath().normalize();
        this.logger = logger;
        this.statusCallback = statusCallback != null ? statusCallback : (u, j, s, m, t) -> {};
        this.completionCallback = completionCallback != null ? completionCallback : (u, ts, a) -> {};

        Files.createDirectories(this.tempRoot);
        QuotaManager.sweepStaleTempDirs(this.tempRoot);

        this.egressProxy = new SafeEgressProxy(null, null, SafeEgressProxy.DEFAULT_IDLE_TIMEOUT_MS);
        this.externalMetadataResolver = externalMetadataResolverOverride != null
                ? externalMetadataResolverOverride
                : new ExternalMetadataResolver(this.egressProxy, this.policy.dnsResolver());

        int workers = config.maxConcurrentJobs();
        int queueCap = config.maxQueuedJobs();
        this.executor = new ThreadPoolExecutor(
                workers,
                workers,
                60L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(queueCap),
                r -> {
                    Thread t = new Thread(r, "fugu-jb-ingest-" + threadCounter.getAndIncrement());
                    t.setDaemon(true);
                    return t;
                }
        );
    }

    public void setDetailedCompletionCallback(DetailedCompletionCallback callback) {
        this.detailedCompletionCallback = callback;
    }

    public ExternalMetadataResolver metadataResolver() {
        return externalMetadataResolver;
    }

    public SafeEgressProxy egressProxy() {
        return egressProxy;
    }

    public SubmitResult submit(UUID ownerUuid, String rawUrl, boolean playlist) {
        return submit(ownerUuid, rawUrl, playlist, false, null);
    }

    public SubmitResult submit(
            UUID ownerUuid,
            String rawUrl,
            boolean playlist,
            boolean autoPlay,
            UUID instanceIdOrNull
    ) {
        Objects.requireNonNull(ownerUuid, "ownerUuid");
        if (closed.get()) {
            return SubmitResult.fail("取り込みサービスは停止中です");
        }
        long now = System.currentTimeMillis();
        IngestPolicy.ValidationOutcome validation = policy.validateEntryUrl(rawUrl);
        if (!validation.allowed()) {
            if (IngestPolicy.EXTERNAL_METADATA_ONLY_ERROR.equals(validation.error())
                    || ("host_not_in_allowlist".equals(validation.error())
                            && IngestPolicy.isExternalMetadataHostUrl(rawUrl))) {
                return SubmitResult.fail(IngestPolicy.EXTERNAL_METADATA_ONLY_ERROR);
            }
            return SubmitResult.fail("URL検証エラー: " + validation.error());
        }
        if (!policy.tryConsumeRateLimit(ownerUuid, now)) {
            return SubmitResult.fail("取り込み回数制限を超えました（少し待ってから再試行してください）");
        }
        String jobId = "job_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        QuotaManager.Reservation reservation = quotaManager.tryReserve(ownerUuid, jobId, config.maxJobBytes());
        if (!reservation.granted()) {
            return SubmitResult.fail("容量上限に達しています: " + reservation.rejectReason());
        }
        ActiveJob job = new ActiveJob(jobId, ownerUuid, now, reservation.reservedBytes());
        activeJobs.put(jobId, job);
        emitStatus(ownerUuid, jobId, "QUEUED", "キューに追加しました", "");
        try {
            executor.execute(new JobTask(job, rawUrl.trim(), playlist, autoPlay, instanceIdOrNull));
            return SubmitResult.ok(jobId);
        } catch (RejectedExecutionException e) {
            releaseJobCleanly(job);
            return SubmitResult.fail("取り込みキューが満杯です");
        }
    }

    public SubmitResult submitSearchTrack(
            UUID ownerUuid,
            String title,
            String artist,
            String coverUrl,
            String sourceKey,
            boolean autoPlay,
            UUID instanceIdOrNull
    ) {
        Objects.requireNonNull(ownerUuid, "ownerUuid");
        if (closed.get()) {
            return SubmitResult.fail("取り込みサービスは停止中です");
        }
        String safeTitle = stripControlChars(title, 180);
        String safeArtist = stripControlChars(artist, 120);
        String safeSourceKey = stripControlChars(sourceKey, 128);
        if (safeTitle.isEmpty()) {
            return SubmitResult.fail("曲名が空のため取り込めません");
        }
        // Pure lexical/host allowlist check on caller thread; full DNS/SSRF validation runs off-thread in worker.
        String safeCover = (coverUrl != null && CatalogSearchModels.isAllowedThumbUrl(coverUrl))
                ? coverUrl.trim()
                : "";
        ExternalMusicUrlParser.ResolvedTrackHint hint = new ExternalMusicUrlParser.ResolvedTrackHint(
                safeTitle,
                safeArtist,
                0L,
                safeCover,
                safeSourceKey
        );
        String sanitizedQuery = ExternalMusicUrlParser.buildYouTubeSearchQuery(hint);
        if (sanitizedQuery.isEmpty()) {
            return SubmitResult.fail("有効な検索クエリを作成できませんでした");
        }
        long now = System.currentTimeMillis();
        if (!policy.tryConsumeRateLimit(ownerUuid, now)) {
            return SubmitResult.fail("取り込み回数制限を超えました（少し待ってから再試行してください）");
        }
        String jobId = "job_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        QuotaManager.Reservation reservation = quotaManager.tryReserve(ownerUuid, jobId, config.maxJobBytes());
        if (!reservation.granted()) {
            return SubmitResult.fail("容量上限に達しています: " + reservation.rejectReason());
        }
        ActiveJob job = new ActiveJob(jobId, ownerUuid, now, reservation.reservedBytes());
        activeJobs.put(jobId, job);
        emitStatus(ownerUuid, jobId, "QUEUED", "キューに追加しました", safeTitle);
        try {
            executor.execute(new SearchTrackJobTask(job, hint, sanitizedQuery, autoPlay, instanceIdOrNull));
            return SubmitResult.ok(jobId);
        } catch (RejectedExecutionException e) {
            releaseJobCleanly(job);
            return SubmitResult.fail("取り込みキューが満杯です");
        }
    }

    private static String stripControlChars(String raw, int maxLen) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(Math.min(raw.length(), maxLen));
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (Character.isISOControl(c)) {
                sb.append(' ');
            } else {
                sb.append(c);
            }
        }
        String cleaned = sb.toString().replaceAll("\\s+", " ").trim();
        return cleaned.length() > maxLen ? cleaned.substring(0, maxLen).trim() : cleaned;
    }

    public boolean cancelJob(String jobId) {
        ActiveJob job = activeJobs.get(jobId);
        if (job == null) {
            return false;
        }
        job.cancelToken.cancel();
        emitStatus(job.ownerUuid, jobId, "ERROR", "管理者によりキャンセルされました", "");
        return true;
    }

    public List<String> activeJobIds() {
        return new ArrayList<>(activeJobs.keySet());
    }

    public int activeJobCount() {
        return activeJobs.size();
    }

    public int egressProxyPort() {
        return egressProxy.getPort();
    }

    public void shutdown() {
        close();
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        for (ActiveJob job : activeJobs.values()) {
            job.cancelToken.cancel();
        }
        // JB-20: Capture ALL unstarted queued tasks and release their quota reservations & job map entries cleanly
        List<Runnable> unstarted = executor.shutdownNow();
        for (Runnable r : unstarted) {
            if (r instanceof JobTask jt) {
                releaseJobCleanly(jt.job);
            } else if (r instanceof SearchTrackJobTask st) {
                releaseJobCleanly(st.job);
            }
        }
        try {
            executor.awaitTermination(5L, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        // Defensively release any remaining unfinalized jobs before closing proxy & sweeping temp
        for (ActiveJob remaining : new ArrayList<>(activeJobs.values())) {
            releaseJobCleanly(remaining);
        }
        try {
            externalMetadataResolver.close();
        } finally {
            egressProxy.close();
            QuotaManager.sweepStaleTempDirs(tempRoot);
        }
    }

    private void releaseJobCleanly(ActiveJob job) {
        if (job != null && job.finalized.compareAndSet(false, true)) {
            quotaManager.releaseReservation(job.jobId);
            activeJobs.remove(job.jobId);
            QuotaManager.deleteTreeNoFollow(tempRoot.resolve(job.jobId));
        }
    }

    private void runJob(ActiveJob job, String url, boolean playlist, boolean autoPlay, UUID instanceIdOrNull) {
        Path jobDir = tempRoot.resolve(job.jobId);
        long committedBytes = 0L;
        List<PublishRecord> publishedRecords = new ArrayList<>();
        try {
            long waitedMs = System.currentTimeMillis() - job.queuedAtMs;
            if (waitedMs > config.queueWaitTimeoutSeconds() * 1000L) {
                emitStatus(job.ownerUuid, job.jobId, "ERROR", "キュー待機タイムアウト", "");
                return;
            }
            if (job.cancelToken.isCancelled()) {
                return;
            }
            Files.createDirectories(jobDir);
            ExternalMusicUrlParser.ClassifiedUrl classified = ExternalMusicUrlParser.classify(url);
            if (!classified.isExternalMetadata() && IngestPolicy.isExternalMetadataHostUrl(url)) {
                emitStatus(job.ownerUuid, job.jobId, "ERROR", IngestPolicy.EXTERNAL_METADATA_ONLY_ERROR, "");
                return;
            }
            boolean effectivePlaylist = playlist || classified.isCollection();
            long deadlineMs = System.currentTimeMillis()
                    + (effectivePlaylist ? config.playlistTimeoutSeconds() : config.singleTimeoutSeconds()) * 1000L;

            // JB-21: ONE single aggregate remaining-byte budget across the ENTIRE job
            QuotaManager.JobByteBudget jobBudget = quotaManager.newJobBudget(job.reservedBytes);

            List<ParsedEntry> entries;
            if (classified.isExternalMetadata()) {
                String sourceLabel = switch (classified.kind()) {
                    case SPOTIFY_TRACK, SPOTIFY_PLAYLIST, SPOTIFY_ALBUM -> "Spotify";
                    case APPLE_SONG, APPLE_ALBUM, APPLE_PLAYLIST -> "Apple Music";
                    default -> "外部";
                };
                emitStatus(job.ownerUuid, job.jobId, "DOWNLOADING", sourceLabel + " から曲情報を取得中...", "");
                ExternalMusicUrlParser.ResolvedCollection collection = externalMetadataResolver.resolve(
                        classified, config.maxPlaylistItems(), deadlineMs, job.cancelToken
                );
                if (job.cancelToken.isCancelled()) {
                    return;
                }
                if (collection == null || collection.tracks().isEmpty()) {
                    emitStatus(job.ownerUuid, job.jobId, "ERROR",
                            "公開曲・公開プレイリストの情報を取得できませんでした（非公開プレイリストは公開設定にしてください）", "");
                    return;
                }
                entries = resolveExternalCollectionToEntries(job, jobDir, collection, deadlineMs);
                if (job.cancelToken.isCancelled()) {
                    return;
                }
                if (entries.isEmpty()) {
                    emitStatus(job.ownerUuid, job.jobId, "ERROR", "YouTube で一致する公開音声が見つかりませんでした", "");
                    return;
                }
            } else {
                if (!policy.validateDirectAudioUrl(url).allowed()) {
                    emitStatus(job.ownerUuid, job.jobId, "ERROR", "URL検証エラー: 許可されていないホストです", "");
                    return;
                }
                emitStatus(job.ownerUuid, job.jobId, "DOWNLOADING", "メタデータを取得中...", "");
                entries = fetchMetadataEntries(job, jobDir, url, effectivePlaylist, deadlineMs);
                if (entries.isEmpty()) {
                    emitStatus(job.ownerUuid, job.jobId, "ERROR", "有効な曲が見つかりませんでした", "");
                    return;
                }
            }

            List<TrackMeta> imported = new ArrayList<>();
            String playlistTitle = null;
            for (int i = 0; i < entries.size(); i++) {
                if (job.cancelToken.isCancelled()) {
                    return;
                }
                if (System.currentTimeMillis() >= deadlineMs) {
                    emitStatus(job.ownerUuid, job.jobId, "ERROR", "取り込みタイムアウト", "");
                    break;
                }
                if (jobBudget.remainingBytes() <= 0L) {
                    emitStatus(job.ownerUuid, job.jobId, "ERROR", "ジョブ容量上限に達しました", "");
                    break;
                }
                ParsedEntry entry = entries.get(i);
                if (playlistTitle == null && entry.playlistTitle() != null && !entry.playlistTitle().isBlank()) {
                    playlistTitle = entry.playlistTitle();
                }
                String progressPrefix = entries.size() > 1 ? ("[" + (i + 1) + "/" + entries.size() + "] ") : "";
                emitStatus(job.ownerUuid, job.jobId, "DOWNLOADING", progressPrefix + "音声を取得中...", entry.title());

                try {
                    PublishRecord outcome = processSingleEntry(
                            job, jobDir.resolve("item-" + i), entry, deadlineMs, jobBudget, committedBytes
                    );
                    if (outcome != null) {
                        publishedRecords.add(outcome);
                        imported.add(outcome.track());
                        committedBytes += outcome.newDiskBytes();
                    }
                } catch (QuotaManager.QuotaExceededException qex) {
                    emitStatus(job.ownerUuid, job.jobId, "ERROR", "容量上限超過のため残りを中断しました", entry.title());
                    break;
                } catch (IngestTimeoutException tex) {
                    emitStatus(job.ownerUuid, job.jobId, "ERROR", "取り込みタイムアウト", entry.title());
                    break;
                }
            }

            if (imported.isEmpty()) {
                emitStatus(job.ownerUuid, job.jobId, "ERROR", "取り込みに失敗しました", "");
                return;
            }

            // Commit quota reservation BEFORE reporting DONE so commit failure rolls back published files
            if (job.finalized.compareAndSet(false, true)) {
                try {
                    quotaManager.commitReservation(job.jobId, committedBytes);
                } catch (QuotaManager.QuotaExceededException qex) {
                    rollbackPublishedRecords(job.ownerUuid, publishedRecords);
                    emitStatus(job.ownerUuid, job.jobId, "ERROR", "容量確定に失敗しました: " + qex.reason(), "");
                    return;
                }
            }

            Album createdAlbum = null;
            if (effectivePlaylist && imported.size() > 1) {
                String albumName = (playlistTitle != null && !playlistTitle.isBlank())
                        ? playlistTitle
                        : ("Playlist " + imported.get(0).title());
                List<String> trackIds = imported.stream().map(TrackMeta::trackId).toList();
                createdAlbum = libraryStore.createAlbum(job.ownerUuid, albumName, trackIds);
            }
            String finalTitle = createdAlbum != null ? createdAlbum.name() : imported.get(0).title();
            emitStatus(job.ownerUuid, job.jobId, "DONE", "取り込み完了 (" + imported.size() + "曲)", finalTitle);
            notifyCompleted(job.ownerUuid, imported, createdAlbum, autoPlay, instanceIdOrNull);
            if (logger != null) {
                logger.info("jukebox ingest done job=" + job.jobId
                        + " sub=" + job.ownerUuid
                        + " count=" + imported.size()
                        + " bytes=" + committedBytes
                        + " url=" + IngestPolicy.redactUrlForLog(url));
            }
        } catch (IngestTimeoutException tex) {
            emitStatus(job.ownerUuid, job.jobId, "ERROR", "取り込みタイムアウト", "");
        } catch (Exception ex) {
            emitStatus(job.ownerUuid, job.jobId, "ERROR", "取り込みエラー: " + ex.getClass().getSimpleName(), "");
            if (logger != null) {
                logger.warning("jukebox ingest failed job=" + job.jobId
                        + " sub=" + job.ownerUuid
                        + " err=" + ex.getClass().getSimpleName()
                        + " url=" + IngestPolicy.redactUrlForLog(url));
            }
        } finally {
            if (job.finalized.compareAndSet(false, true)) {
                try {
                    quotaManager.commitReservation(job.jobId, committedBytes);
                } catch (QuotaManager.QuotaExceededException qex) {
                    rollbackPublishedRecords(job.ownerUuid, publishedRecords);
                }
            }
            QuotaManager.deleteTreeNoFollow(jobDir);
            activeJobs.remove(job.jobId);
        }
    }

    private void notifyCompleted(
            UUID ownerUuid,
            List<TrackMeta> tracks,
            Album createdAlbum,
            boolean autoPlay,
            UUID instanceIdOrNull
    ) {
        DetailedCompletionCallback detailed = this.detailedCompletionCallback;
        if (detailed != null) {
            detailed.onCompleted(ownerUuid, tracks, createdAlbum, autoPlay, instanceIdOrNull);
        } else {
            completionCallback.onCompleted(ownerUuid, tracks, createdAlbum);
        }
    }

    private void runSearchTrackJob(
            ActiveJob job,
            ExternalMusicUrlParser.ResolvedTrackHint hint,
            String sanitizedQuery,
            boolean autoPlay,
            UUID instanceIdOrNull
    ) {
        Path jobDir = tempRoot.resolve(job.jobId);
        long committedBytes = 0L;
        List<PublishRecord> publishedRecords = new ArrayList<>();
        try {
            long waitedMs = System.currentTimeMillis() - job.queuedAtMs;
            if (waitedMs > config.queueWaitTimeoutSeconds() * 1000L) {
                emitStatus(job.ownerUuid, job.jobId, "ERROR", "キュー待機タイムアウト", hint.title());
                return;
            }
            if (job.cancelToken.isCancelled()) {
                return;
            }
            Files.createDirectories(jobDir);
            long deadlineMs = System.currentTimeMillis() + config.singleTimeoutSeconds() * 1000L;
            QuotaManager.JobByteBudget jobBudget = quotaManager.newJobBudget(job.reservedBytes);

            emitStatus(job.ownerUuid, job.jobId, "DOWNLOADING", "YouTube から候補を検索中...", hint.title());
            ParsedEntry entry = searchFirstValidYouTubeEntry(
                    job, jobDir, sanitizedQuery, hint, "", hint.coverUrl(), deadlineMs
            );
            if (job.cancelToken.isCancelled()) {
                return;
            }
            if (entry == null) {
                emitStatus(job.ownerUuid, job.jobId, "ERROR", "一致する公開音声が見つかりませんでした", hint.title());
                return;
            }
            emitStatus(job.ownerUuid, job.jobId, "DOWNLOADING", "音声を取得中...", entry.title());
            PublishRecord outcome = processSingleEntry(
                    job, jobDir.resolve("item-0"), entry, deadlineMs, jobBudget, committedBytes
            );
            if (outcome == null) {
                emitStatus(job.ownerUuid, job.jobId, "ERROR", "取り込みに失敗しました", entry.title());
                return;
            }
            publishedRecords.add(outcome);
            committedBytes += outcome.newDiskBytes();
            if (job.finalized.compareAndSet(false, true)) {
                try {
                    quotaManager.commitReservation(job.jobId, committedBytes);
                } catch (QuotaManager.QuotaExceededException qex) {
                    rollbackPublishedRecords(job.ownerUuid, publishedRecords);
                    emitStatus(job.ownerUuid, job.jobId, "ERROR", "容量確定に失敗しました: " + qex.reason(), entry.title());
                    return;
                }
            }
            List<TrackMeta> imported = List.of(outcome.track());
            emitStatus(job.ownerUuid, job.jobId, "DONE", autoPlay ? "取込完了・再生開始" : "取り込み完了 (1曲)", outcome.track().title());
            notifyCompleted(job.ownerUuid, imported, null, autoPlay, instanceIdOrNull);
            if (logger != null) {
                logger.info("jukebox search-ingest done job=" + job.jobId
                        + " sub=" + job.ownerUuid
                        + " bytes=" + committedBytes
                        + " autoPlay=" + autoPlay);
            }
        } catch (QuotaManager.QuotaExceededException qex) {
            emitStatus(job.ownerUuid, job.jobId, "ERROR", "容量上限超過のため中断しました", hint.title());
        } catch (IngestTimeoutException tex) {
            emitStatus(job.ownerUuid, job.jobId, "ERROR", "取り込みタイムアウト", hint.title());
        } catch (Exception ex) {
            emitStatus(job.ownerUuid, job.jobId, "ERROR", "取り込みエラー: " + ex.getClass().getSimpleName(), hint.title());
            if (logger != null) {
                logger.warning("jukebox search-ingest failed job=" + job.jobId
                        + " sub=" + job.ownerUuid
                        + " err=" + ex.getClass().getSimpleName());
            }
        } finally {
            if (job.finalized.compareAndSet(false, true)) {
                try {
                    quotaManager.commitReservation(job.jobId, committedBytes);
                } catch (QuotaManager.QuotaExceededException qex) {
                    rollbackPublishedRecords(job.ownerUuid, publishedRecords);
                }
            }
            QuotaManager.deleteTreeNoFollow(jobDir);
            activeJobs.remove(job.jobId);
        }
    }

    private List<ParsedEntry> resolveExternalCollectionToEntries(
            ActiveJob job,
            Path jobDir,
            ExternalMusicUrlParser.ResolvedCollection collection,
            long deadlineMs
    ) throws IOException {
        List<ExternalMusicUrlParser.ResolvedTrackHint> hints = collection.tracks();
        int cap = Math.min(hints.size(), config.maxPlaylistItems());
        List<ParsedEntry> out = new ArrayList<>(cap);
        for (int i = 0; i < cap; i++) {
            if (job.cancelToken.isCancelled()) {
                break;
            }
            if (System.currentTimeMillis() >= deadlineMs) {
                throw new IngestTimeoutException("External metadata search exceeded deadline");
            }
            ExternalMusicUrlParser.ResolvedTrackHint hint = hints.get(i);
            String query = ExternalMusicUrlParser.buildYouTubeSearchQuery(hint);
            if (query.isEmpty()) {
                continue;
            }
            String prefix = cap > 1 ? ("[" + (i + 1) + "/" + cap + "] ") : "";
            emitStatus(job.ownerUuid, job.jobId, "DOWNLOADING", prefix + "YouTube から候補を検索中...", hint.title());
            ParsedEntry entry = searchFirstValidYouTubeEntry(
                    job, jobDir, query, hint, collection.collectionTitle(), collection.coverUrl(), deadlineMs
            );
            if (entry != null) {
                out.add(entry);
            }
        }
        return out;
    }

    private ParsedEntry searchFirstValidYouTubeEntry(
            ActiveJob job,
            Path jobDir,
            String sanitizedQuery,
            ExternalMusicUrlParser.ResolvedTrackHint hint,
            String collectionTitle,
            String collectionCoverUrl,
            long deadlineMs
    ) throws IOException {
        List<String> args = IngestPolicy.buildSearchMetadataArgs(
                config.ytDlpPath(), egressProxy.getProxyUrl(), sanitizedQuery
        );
        Duration timeout = remainingTimeout(deadlineMs, 45L);
        ProcessTreeRunner.ProcessResult res = ProcessTreeRunner.run(
                args, jobDir, timeout, job.cancelToken, METADATA_STDOUT_CAP
        );
        if (res.timedOut()) {
            throw new IngestTimeoutException("YouTube search metadata timed out");
        }
        if (!res.success()) {
            return null;
        }
        return parseFirstValidYouTubeSearchEntry(
                res.stdout(), hint, collectionTitle, collectionCoverUrl, deadlineMs, job.cancelToken
        );
    }

    ParsedEntry parseFirstValidYouTubeSearchEntry(
            String stdout,
            ExternalMusicUrlParser.ResolvedTrackHint hint,
            String collectionTitle,
            String collectionCoverUrl,
            long deadlineMs,
            ProcessTreeRunner.CancellationToken cancelToken
    ) throws IOException {
        if (stdout == null || stdout.isBlank()) {
            return null;
        }
        for (String line : stdout.split("\r?\n")) {
            if (cancelToken != null && cancelToken.isCancelled()) {
                return null;
            }
            if (System.currentTimeMillis() >= deadlineMs) {
                throw new IngestTimeoutException("YouTube search metadata parsing exceeded deadline");
            }
            String trimmed = line.trim();
            if (trimmed.isEmpty() || !trimmed.startsWith("{")) {
                continue;
            }
            try {
                Map<String, Object> obj = ExternalJsonParser.parseObject(trimmed);
                String entryUrl = resolveEntryUrl(obj, "");
                if (entryUrl.isEmpty() || !policy.validateYouTubeSearchCandidateUrl(entryUrl).allowed()) {
                    continue;
                }
                if (isLiveEntry(obj)) {
                    continue;
                }
                double durSec = ExternalJsonParser.optDouble(obj, "duration", 0.0);
                if (!isMetadataDurationAccepted(durSec, null)) {
                    continue;
                }
                String title = !hint.title().isBlank()
                        ? hint.title()
                        : ExternalJsonParser.optString(obj, "title", "Untitled");
                String artist = hint.artist();
                if (artist == null || artist.isBlank()) {
                    artist = ExternalJsonParser.optString(obj, "artist", "");
                }
                if (artist.isEmpty()) {
                    artist = ExternalJsonParser.optString(obj, "uploader", "");
                }
                if (artist.isEmpty()) {
                    artist = ExternalJsonParser.optString(obj, "channel", "");
                }
                String sourceKey = hint.sourceKey();
                if (sourceKey == null || sourceKey.isBlank()) {
                    String extractor = ExternalJsonParser.optString(obj, "extractor_key", "yt");
                    String id = ExternalJsonParser.optString(obj, "id", "");
                    sourceKey = id.isEmpty() ? "" : (extractor.toLowerCase(Locale.ROOT) + ":" + id);
                }
                List<CoverArtService.ThumbnailInfo> thumbs = extractThumbnails(obj);
                String extCover = !hint.coverUrl().isBlank() ? hint.coverUrl() : collectionCoverUrl;
                String validatedExtCover = (extCover != null && !extCover.isBlank() && policy.isSafeExternalUrl(extCover))
                        ? extCover
                        : "";
                String ytThumb = ExternalJsonParser.optString(obj, "thumbnail", "");
                String fallbackThumb = !validatedExtCover.isEmpty() ? validatedExtCover : ytThumb;
                String plTitle = collectionTitle != null ? collectionTitle : "";
                return new ParsedEntry(
                        entryUrl,
                        title,
                        artist,
                        Math.max(1L, Math.round(durSec * 1000.0)),
                        sourceKey,
                        thumbs,
                        fallbackThumb,
                        plTitle
                );
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private List<ParsedEntry> fetchMetadataEntries(
            ActiveJob job,
            Path jobDir,
            String url,
            boolean playlist,
            long deadlineMs
    ) throws IOException {
        List<String> args = playlist
                ? IngestPolicy.buildPlaylistMetadataArgs(config.ytDlpPath(), egressProxy.getProxyUrl(), config.maxPlaylistItems(), url)
                : IngestPolicy.buildSingleMetadataArgs(config.ytDlpPath(), egressProxy.getProxyUrl(), url);
        Duration timeout = remainingTimeout(deadlineMs, 60L);
        ProcessTreeRunner.ProcessResult res = ProcessTreeRunner.run(
                args, jobDir, timeout, job.cancelToken, METADATA_STDOUT_CAP
        );
        if (res.timedOut()) {
            throw new IngestTimeoutException("Metadata fetch timed out");
        }
        if (!res.success()) {
            return List.of();
        }
        List<ParsedEntry> out = new ArrayList<>();
        String[] lines = res.stdout().split("\r?\n");
        for (String line : lines) {
            if (out.size() >= config.maxPlaylistItems()) {
                break;
            }
            if (job.cancelToken.isCancelled()) {
                break;
            }
            if (System.currentTimeMillis() >= deadlineMs) {
                throw new IngestTimeoutException("Metadata parsing exceeded deadline");
            }
            String trimmed = line.trim();
            if (trimmed.isEmpty() || !trimmed.startsWith("{")) {
                continue;
            }
            try {
                Map<String, Object> obj = ExternalJsonParser.parseObject(trimmed);
                String entryUrl = resolveEntryUrl(obj, url);
                if (!policy.validateDirectAudioUrl(entryUrl).allowed()) {
                    continue;
                }
                if (isLiveEntry(obj)) {
                    continue;
                }
                double durSec = ExternalJsonParser.optDouble(obj, "duration", 0.0);
                // JB-22: Reject missing/zero/negative metadata duration BEFORE download unless bounded probe confirms
                if (!isMetadataDurationAccepted(durSec, null)) {
                    Double probedSec = null;
                    if (playlist) {
                        probedSec = probeEntryMetadataDurationSeconds(job, jobDir, entryUrl, deadlineMs);
                    }
                    if (!isMetadataDurationAccepted(durSec, probedSec)) {
                        continue;
                    }
                    durSec = probedSec;
                }
                String title = ExternalJsonParser.optString(obj, "title", "Untitled");
                String artist = ExternalJsonParser.optString(obj, "artist", "");
                if (artist.isEmpty()) {
                    artist = ExternalJsonParser.optString(obj, "uploader", "");
                }
                if (artist.isEmpty()) {
                    artist = ExternalJsonParser.optString(obj, "channel", "");
                }
                String extractor = ExternalJsonParser.optString(obj, "extractor_key", "yt");
                String id = ExternalJsonParser.optString(obj, "id", "");
                String sourceKey = id.isEmpty() ? "" : (extractor.toLowerCase(Locale.ROOT) + ":" + id);
                String plTitle = ExternalJsonParser.optString(obj, "playlist_title", "");
                List<CoverArtService.ThumbnailInfo> thumbs = extractThumbnails(obj);
                String fallbackThumb = ExternalJsonParser.optString(obj, "thumbnail", "");
                out.add(new ParsedEntry(
                        entryUrl,
                        title,
                        artist,
                        Math.max(1L, Math.round(durSec * 1000.0)),
                        sourceKey,
                        thumbs,
                        fallbackThumb,
                        plTitle
                ));
            } catch (IngestTimeoutException tex) {
                throw tex;
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    private Double probeEntryMetadataDurationSeconds(
            ActiveJob job,
            Path jobDir,
            String entryUrl,
            long deadlineMs
    ) throws IOException {
        Duration timeout = remainingTimeout(deadlineMs, 15L);
        List<String> args = IngestPolicy.buildSingleMetadataArgs(config.ytDlpPath(), egressProxy.getProxyUrl(), entryUrl);
        ProcessTreeRunner.ProcessResult res = ProcessTreeRunner.run(
                args, jobDir, timeout, job.cancelToken, METADATA_STDOUT_CAP
        );
        if (res.timedOut()) {
            throw new IngestTimeoutException("Duration metadata probe timed out");
        }
        if (!res.success()) {
            return null;
        }
        for (String line : res.stdout().split("\r?\n")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("{")) {
                try {
                    Map<String, Object> obj = ExternalJsonParser.parseObject(trimmed);
                    if (isLiveEntry(obj)) {
                        return null;
                    }
                    double dur = ExternalJsonParser.optDouble(obj, "duration", 0.0);
                    if (dur > 0.0) {
                        return dur;
                    }
                } catch (Exception ignored) {
                }
            }
        }
        return null;
    }

    private Double probeLocalDurationSeconds(
            Path localFile,
            Path workDir,
            long deadlineMs,
            ProcessTreeRunner.CancellationToken cancelToken
    ) throws IOException {
        Duration timeout = remainingTimeout(deadlineMs, 15L);
        List<String> args = IngestPolicy.buildFfprobeDurationArgs(config.ffprobePath(), localFile);
        ProcessTreeRunner.ProcessResult res = ProcessTreeRunner.run(
                args, workDir, timeout, cancelToken, 4096
        );
        if (res.timedOut()) {
            throw new IngestTimeoutException("ffprobe duration probe timed out");
        }
        if (!res.success()) {
            return null;
        }
        String text = res.stdout().trim();
        if (text.isEmpty()) {
            return null;
        }
        try {
            double parsed = Double.parseDouble(text.split("\s+")[0]);
            return Double.isFinite(parsed) && parsed > 0.0 ? parsed : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Pre-download metadata duration gate (JB-22):
     * Rejects missing/zero/negative metadata duration unless a bounded probe establishes 0 < d <= maxDurationSeconds.
     */
    boolean isMetadataDurationAccepted(double metadataDurationSec, Double probedDurationSec) {
        if (Double.isFinite(metadataDurationSec) && metadataDurationSec > 0.0) {
            return policy.isDurationAllowed(metadataDurationSec);
        }
        return probedDurationSec != null && policy.isDurationAllowed(probedDurationSec);
    }

    /**
     * Post-decode actual duration gate (JB-22): derives real duration from .viz or ffprobe and checks policy.
     */
    long validateDecodedDurationMs(VizFile viz, Double ffprobeDurationSec) {
        double actualSec = 0.0;
        if (viz != null && viz.frameCount() > 0 && viz.frameStepMs() > 0) {
            actualSec = (viz.frameCount() * (double) viz.frameStepMs()) / 1000.0;
        } else if (ffprobeDurationSec != null && Double.isFinite(ffprobeDurationSec)) {
            actualSec = ffprobeDurationSec;
        }
        if (!policy.isDurationAllowed(actualSec)) {
            return -1L;
        }
        return Math.max(1L, Math.round(actualSec * 1000.0));
    }

    private PublishRecord processSingleEntry(
            ActiveJob job,
            Path itemDir,
            ParsedEntry entry,
            long deadlineMs,
            QuotaManager.JobByteBudget jobBudget,
            long committedBytesSoFar
    ) throws IOException {
        Files.createDirectories(itemDir);
        try {
            long dlCap = jobBudget.remainingBytes();
            if (dlCap <= 0L) {
                throw new QuotaManager.QuotaExceededException("job_aggregate_budget_exceeded");
            }
            // Stage 2: download audio via SafeEgressProxy bounded by REMAINING aggregate job budget
            List<String> dlArgs = IngestPolicy.buildDownloadAudioArgs(
                    config.ytDlpPath(),
                    egressProxy.getProxyUrl(),
                    dlCap,
                    "input.%(ext)s",
                    entry.url()
            );
            ProcessTreeRunner.ProcessResult dlRes = ProcessTreeRunner.run(
                    dlArgs, itemDir, remainingTimeout(deadlineMs, 120L), job.cancelToken,
                    ProcessTreeRunner.DEFAULT_MAX_OUTPUT_BYTES
            );
            if (dlRes.timedOut()) {
                throw new IngestTimeoutException("Audio download timed out");
            }
            if (!dlRes.success()) {
                return null;
            }
            Optional<Path> downloaded = findDownloadedInput(itemDir);
            if (downloaded.isEmpty()) {
                return null;
            }
            long dlSize = Files.size(downloaded.get());
            if (dlSize <= 0L) {
                return null;
            }
            jobBudget.consume(dlSize);

            // Stage 3: local-only ffmpeg transcode (-protocol_whitelist file,pipe)
            if (jobBudget.remainingBytes() <= 0L) {
                throw new QuotaManager.QuotaExceededException("job_aggregate_budget_exceeded");
            }
            String format = config.audioFormat();
            String ext = "flac".equalsIgnoreCase(format) ? ".flac" : ".ogg";
            Path transcoded = itemDir.resolve("encoded" + ext);
            List<String> ffArgs = IngestPolicy.buildFfmpegTranscodeArgs(
                    config.ffmpegPath(),
                    downloaded.get(),
                    transcoded,
                    format,
                    config.audioBitrateKbps(),
                    config.loudnorm()
            );
            ProcessTreeRunner.ProcessResult ffRes = ProcessTreeRunner.run(
                    ffArgs, itemDir, remainingTimeout(deadlineMs, 120L), job.cancelToken,
                    ProcessTreeRunner.DEFAULT_MAX_OUTPUT_BYTES
            );
            if (ffRes.timedOut()) {
                throw new IngestTimeoutException("ffmpeg transcode timed out");
            }
            if (!ffRes.success() || !Files.isRegularFile(transcoded)) {
                return null;
            }
            long outSize = Files.size(transcoded);
            if (outSize <= 0L) {
                return null;
            }
            jobBudget.consume(outSize);
            String audioHash = sha256File(transcoded);

            // Stage 4: Streaming PCM -> ServerFftAnalyzer -> staged VizFile (BEFORE publishing permanent audio!)
            emitStatus(job.ownerUuid, job.jobId, "ANALYZING", "波形・ビート解析中...", entry.title());
            Path finalViz = libraryStore.vizFilePath(audioHash);
            VizFile vizObj = null;
            byte[] vizBytes = null;
            if (Files.isRegularFile(finalViz)) {
                vizObj = libraryStore.loadVizFile(audioHash).orElse(null);
            } else {
                List<String> pcmArgs = IngestPolicy.buildFfmpegPcmVizArgs(config.ffmpegPath(), transcoded);
                ProcessTreeRunner.StreamingResult<VizFile> vizRes = ProcessTreeRunner.runStreamingStdout(
                        pcmArgs,
                        itemDir,
                        remainingTimeout(deadlineMs, 90L),
                        job.cancelToken,
                        ServerFftAnalyzer::analyzePcm22050Mono16LE
                );
                if (vizRes.timedOut()) {
                    throw new IngestTimeoutException("FFT analysis timed out");
                }
                if (!vizRes.success() || vizRes.value() == null) {
                    return null;
                }
                vizObj = vizRes.value();
                vizBytes = vizObj.toBytes();
                jobBudget.consume(vizBytes.length);
            }

            // JB-22: Re-check actual decoded duration via policy.isDurationAllowed BEFORE publishing!
            Double ffprobeSec = (vizObj == null || vizObj.frameCount() <= 0)
                    ? probeLocalDurationSeconds(transcoded, itemDir, deadlineMs, job.cancelToken)
                    : null;
            long verifiedDurationMs = validateDecodedDurationMs(vizObj, ffprobeSec);
            if (verifiedDurationMs <= 0L) {
                return null;
            }

            // Stage 5: Cover art 4-stage pipeline with shared deadlineEpochMs + cancel AtomicBoolean (JB-22)
            if (job.cancelToken.isCancelled()) {
                return null;
            }
            if (System.currentTimeMillis() >= deadlineMs) {
                throw new IngestTimeoutException("Deadline expired before cover search");
            }
            emitStatus(job.ownerUuid, job.jobId, "COVER_SEARCH", "カバーアート検索中...", entry.title());
            CoverArtService.CoverStageResult cover = coverArtService.resolveCoverStaged(
                    entry.title(),
                    entry.artist(),
                    verifiedDurationMs,
                    entry.thumbnails(),
                    entry.fallbackThumbUrl(),
                    false,
                    deadlineMs,
                    job.cancelToken.cancelledFlag()
            );
            byte[] coverPngBytes = null;
            String coverHash = "";
            String coverSource = "";
            if (cover.present()) {
                coverHash = cover.coverHash();
                coverSource = cover.coverSource();
                Path finalCover = libraryStore.coverFilePath(coverHash);
                if (!Files.isRegularFile(finalCover) && cover.pngBytes() != null) {
                    jobBudget.consume(cover.pngBytes().length);
                    coverPngBytes = cover.pngBytes();
                }
            }

            // Stage 6: Atomic Publish ONLY AFTER all stages succeeded (charged against aggregate jobBudget; rolling back on failure)
            return publishStagedArtifacts(
                    job.ownerUuid,
                    jobBudget,
                    audioHash,
                    format,
                    transcoded,
                    outSize,
                    vizObj,
                    vizBytes,
                    coverHash,
                    coverSource,
                    coverPngBytes,
                    entry.title(),
                    entry.artist(),
                    verifiedDurationMs,
                    entry.sourceKey()
            );
        } finally {
            QuotaManager.deleteTreeNoFollow(itemDir);
        }
    }

    PublishRecord publishStagedArtifacts(
            UUID ownerUuid,
            long remainingReservationBytes,
            String audioHash,
            String format,
            Path stagedAudioFile,
            long audioSize,
            VizFile vizObj,
            byte[] vizBytes,
            String coverHash,
            String coverSource,
            byte[] coverPngBytes,
            String title,
            String artist,
            long verifiedDurationMs,
            String sourceKey
    ) throws IOException {
        return publishStagedArtifacts(
                ownerUuid,
                quotaManager.newJobBudget(Math.max(0L, remainingReservationBytes)),
                audioHash,
                format,
                stagedAudioFile,
                audioSize,
                vizObj,
                vizBytes,
                coverHash,
                coverSource,
                coverPngBytes,
                title,
                artist,
                verifiedDurationMs,
                sourceKey
        );
    }

    /**
     * Publishes staged audio, .viz, and cover artifacts atomically using QuotaManager.wrapCountedStream
     * against the aggregate jobBudget (charging every final permanent write against jobBudget.remainingBytes()
     * so staged + permanent bytes never exceed reservation), rolling back newly written files on any failure (JB-21).
     */
    PublishRecord publishStagedArtifacts(
            UUID ownerUuid,
            QuotaManager.JobByteBudget jobBudget,
            String audioHash,
            String format,
            Path stagedAudioFile,
            long audioSize,
            VizFile vizObj,
            byte[] vizBytes,
            String coverHash,
            String coverSource,
            byte[] coverPngBytes,
            String title,
            String artist,
            long verifiedDurationMs,
            String sourceKey
    ) throws IOException {
        Objects.requireNonNull(jobBudget, "jobBudget");
        if (!policy.isDurationAllowed(verifiedDurationMs / 1000.0)) {
            throw new IllegalArgumentException("Decoded duration violates ingest policy: " + verifiedDurationMs + "ms");
        }
        Path finalAudio = libraryStore.audioFilePath(audioHash, format);
        Path finalViz = libraryStore.vizFilePath(audioHash);
        Path finalCover = (coverHash != null && !coverHash.isEmpty()) ? libraryStore.coverFilePath(coverHash) : null;

        boolean writeAudio = !Files.isRegularFile(finalAudio);
        boolean writeViz = vizBytes != null && !Files.isRegularFile(finalViz);
        boolean writeCover = finalCover != null && coverPngBytes != null && !Files.isRegularFile(finalCover);

        long totalNewBytes = (writeAudio ? audioSize : 0L)
                + (writeViz ? vizBytes.length : 0L)
                + (writeCover ? coverPngBytes.length : 0L);
        if (totalNewBytes > jobBudget.remainingBytes()) {
            throw new QuotaManager.QuotaExceededException("publish_exceeds_aggregate_job_budget");
        }

        List<Path> newlyCreated = new ArrayList<>();
        try {
            if (writeAudio) {
                try (InputStream in = Files.newInputStream(stagedAudioFile)) {
                    long written = writeAtomicCounted(finalAudio, in, jobBudget.remainingBytes());
                    jobBudget.consume(written);
                }
                newlyCreated.add(finalAudio);
            }
            if (writeViz) {
                long written = writeAtomicCounted(finalViz, new ByteArrayInputStream(vizBytes), jobBudget.remainingBytes());
                jobBudget.consume(written);
                newlyCreated.add(finalViz);
                if (vizObj != null) {
                    libraryStore.cacheVizFile(audioHash, vizObj);
                }
            }
            if (writeCover) {
                long written = writeAtomicCounted(finalCover, new ByteArrayInputStream(coverPngBytes), jobBudget.remainingBytes());
                jobBudget.consume(written);
                newlyCreated.add(finalCover);
            }

            long nowSec = Instant.now().getEpochSecond();
            String trackId = "trk_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
            TrackMeta track = new TrackMeta(
                    trackId,
                    audioHash,
                    coverHash == null ? "" : coverHash,
                    title,
                    artist,
                    verifiedDurationMs,
                    sourceKey == null ? "" : sourceKey,
                    format,
                    coverSource == null ? "" : coverSource,
                    nowSec
            );
            boolean trackAdded = false;
            try {
                libraryStore.addTrack(ownerUuid, track);
                trackAdded = true;
                if (libraryStore.findMediaAsset(audioHash).isEmpty()) {
                    libraryStore.registerMediaAsset(new LibraryStore.MediaAssetEntry(
                            audioHash, format, audioSize, verifiedDurationMs, coverHash == null ? "" : coverHash, nowSec
                    ));
                }
            } catch (Exception regEx) {
                if (trackAdded) {
                    try {
                        libraryStore.removeTrack(ownerUuid, trackId);
                    } catch (IOException ignored) {
                    }
                }
                throw regEx;
            }
            return new PublishRecord(track, totalNewBytes, newlyCreated);
        } catch (Exception ex) {
            rollbackFiles(newlyCreated);
            if (ex instanceof IOException io) {
                throw io;
            }
            if (ex instanceof RuntimeException rt) {
                throw rt;
            }
            throw new IOException("Publish failed", ex);
        }
    }

    private long writeAtomicCounted(Path target, InputStream source, long maxBytes) throws IOException {
        Path abs = target.toAbsolutePath().normalize();
        Path parent = abs.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path tmp = (parent != null ? parent : Path.of("."))
                .resolve(abs.getFileName() + ".tmp." + UUID.randomUUID());
        boolean moved = false;
        long totalWritten = 0L;
        try {
            try (OutputStream rawOut = Files.newOutputStream(tmp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                 OutputStream counted = quotaManager.wrapCountedStream(rawOut, maxBytes)) {
                byte[] buf = new byte[16_384];
                int n;
                while ((n = source.read(buf)) != -1) {
                    counted.write(buf, 0, n);
                    totalWritten += n;
                }
                counted.flush();
            }
            try (FileChannel ch = FileChannel.open(tmp, StandardOpenOption.WRITE)) {
                ch.force(true);
            }
            try {
                Files.move(tmp, abs, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, abs, StandardCopyOption.REPLACE_EXISTING);
            }
            moved = true;
            return totalWritten;
        } finally {
            if (!moved) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException ignored) {
                }
            }
        }
    }

    private void rollbackPublishedRecords(UUID ownerUuid, List<PublishRecord> records) {
        for (PublishRecord rec : records) {
            rollbackFiles(rec.newlyCreatedFiles());
            if (rec.track() != null) {
                try {
                    libraryStore.removeTrack(ownerUuid, rec.track().trackId());
                } catch (IOException ignored) {
                }
            }
        }
    }

    private static void rollbackFiles(List<Path> files) {
        for (Path p : files) {
            try {
                Files.deleteIfExists(p);
            } catch (IOException ignored) {
            }
        }
    }

    private static boolean isLiveEntry(Map<String, Object> obj) {
        if (Boolean.TRUE.equals(obj.get("is_live"))) {
            return true;
        }
        String liveStatus = ExternalJsonParser.optString(obj, "live_status", "");
        return "is_live".equalsIgnoreCase(liveStatus) || "is_upcoming".equalsIgnoreCase(liveStatus);
    }

    private static Optional<Path> findDownloadedInput(Path itemDir) throws IOException {
        try (var s = Files.list(itemDir)) {
            return s.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().startsWith("input."))
                    .filter(p -> !p.getFileName().toString().endsWith(".part"))
                    .findFirst();
        }
    }

    private static String resolveEntryUrl(Map<String, Object> obj, String fallbackUrl) {
        String web = ExternalJsonParser.optString(obj, "webpage_url", "");
        if (!web.isEmpty()) return web;
        String u = ExternalJsonParser.optString(obj, "url", "");
        if (u.startsWith("http://") || u.startsWith("https://")) return u;
        String id = ExternalJsonParser.optString(obj, "id", "");
        String ie = ExternalJsonParser.optString(obj, "ie_key", "");
        if (ie.isEmpty()) {
            ie = ExternalJsonParser.optString(obj, "extractor_key", "");
        }
        if (!id.isEmpty() && "Youtube".equalsIgnoreCase(ie)) {
            return "https://www.youtube.com/watch?v=" + id;
        }
        return fallbackUrl;
    }

    @SuppressWarnings("unchecked")
    private static List<CoverArtService.ThumbnailInfo> extractThumbnails(Map<String, Object> obj) {
        List<Object> raw = ExternalJsonParser.optList(obj, "thumbnails");
        List<CoverArtService.ThumbnailInfo> out = new ArrayList<>();
        for (Object item : raw) {
            if (item instanceof Map<?, ?> m) {
                Map<String, Object> tm = (Map<String, Object>) m;
                String u = ExternalJsonParser.optString(tm, "url", "");
                int w = ExternalJsonParser.optInt(tm, "width", 0);
                int h = ExternalJsonParser.optInt(tm, "height", 0);
                if (!u.isEmpty()) {
                    out.add(new CoverArtService.ThumbnailInfo(u, w, h));
                }
            }
        }
        return out;
    }

    /**
     * Computes remaining timeout against shared job deadline without any artificial 5s floor (JB-22).
     * Throws IngestTimeoutException immediately when deadline has expired.
     */
    static Duration remainingTimeout(long deadlineMs, long maxCapSec) throws IngestTimeoutException {
        long remMs = deadlineMs - System.currentTimeMillis();
        if (remMs <= 0L) {
            throw new IngestTimeoutException("Ingest job deadline exceeded");
        }
        return Duration.ofMillis(Math.min(remMs, maxCapSec * 1000L));
    }

    private static String sha256File(Path file) throws IOException {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[16_384];
            try (InputStream in = Files.newInputStream(file)) {
                int n;
                while ((n = in.read(buf)) != -1) {
                    md.update(buf, 0, n);
                }
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private void emitStatus(UUID ownerUuid, String jobId, String state, String message, String title) {
        try {
            statusCallback.onStatus(ownerUuid, jobId, state, message, title == null ? "" : title);
        } catch (Exception ignored) {
        }
    }
}
