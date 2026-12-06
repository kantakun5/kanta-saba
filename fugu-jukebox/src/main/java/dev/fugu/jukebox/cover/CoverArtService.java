package dev.fugu.jukebox.cover;

import dev.fugu.jukebox.core.cover.CoverArtMatcher;
import dev.fugu.jukebox.core.security.SafeEgressProxy;
import dev.fugu.jukebox.core.security.UrlSafety;
import dev.fugu.jukebox.ingest.ExternalJsonParser;
import dev.fugu.jukebox.store.AtomicFileStore;
import dev.fugu.jukebox.store.LibraryStore;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;

/**
 * 4-stage official cover art lookup and SSRF-safe 512x512 PNG caching pipeline:
 * Step 0: yt-dlp official square thumbnail check
 * Step 1: iTunes Search API (JP -> US, 600x600bb, 3.5s rate limit)
 * Step 2: MusicBrainz v2 (1.1s/req + User-Agent) + Cover Art Archive (front-500)
 * Step 3: yt-dlp thumbnail fallback
 *
 * Security hardening (JB-22 / JB-25 / JB-26):
 * - Requires SafeEgressProxy for all remote fetches (fails closed if absent; no unpinned DNS fallback).
 * - Inspects image dimensions & pixel count via ImageReader BEFORE full pixel decode (anti-decompression bomb).
 * - Honors shared job deadlineEpochMs & AtomicBoolean cancellation across all HTTP hops and rate-limit sleeps.
 */
public final class CoverArtService {
    public static final int TARGET_SIZE_PX = 512;
    public static final int MAX_IMAGE_BYTES = 2 * 1024 * 1024;
    public static final int MAX_DECODE_DIMENSION = 4096;
    public static final long MAX_DECODE_PIXELS = 16_000_000L;
    public static final int HTTP_TIMEOUT_MS = 5_000;
    public static final int MAX_REDIRECTS = 5;
    public static final String MUSICBRAINZ_USER_AGENT = "FuguJukebox/0.1 (https://fugu.local)";
    private static final long ITUNES_INTERVAL_MS = 3_500L;
    private static final long MUSICBRAINZ_INTERVAL_MS = 1_100L;
    private static final long DEFAULT_LOOKUP_BUDGET_MS = 30_000L;

    public record ThumbnailInfo(String url, int width, int height) {
    }

    public record CoverResult(String coverHash, String coverSource) {
        public static final CoverResult EMPTY = new CoverResult("", "");

        public boolean present() {
            return coverHash != null && !coverHash.isEmpty();
        }
    }

    public record CoverStageResult(String coverHash, String coverSource, byte[] pngBytes) {
        public static final CoverStageResult EMPTY = new CoverStageResult("", "", null);

        public boolean present() {
            return coverHash != null && !coverHash.isEmpty();
        }
    }

    private record NormalizedImage(String sha256, byte[] pngBytes) {
    }

    private final LibraryStore libraryStore;
    private final UrlSafety.DnsResolver dnsResolver;
    private final Logger logger;
    private volatile Proxy egressProxy;
    private final Object itunesRateLock = new Object();
    private final Object mbRateLock = new Object();
    private long nextItunesMs = 0L;
    private long nextMbMs = 0L;

    public CoverArtService(LibraryStore libraryStore, Logger logger) {
        this(libraryStore, UrlSafety.SYSTEM_DNS, null, logger);
    }

    public CoverArtService(LibraryStore libraryStore, UrlSafety.DnsResolver dnsResolver, Logger logger) {
        this(libraryStore, dnsResolver, null, logger);
    }

    public CoverArtService(LibraryStore libraryStore, SafeEgressProxy safeEgressProxy, Logger logger) {
        this(libraryStore, UrlSafety.SYSTEM_DNS, safeEgressProxy, logger);
    }

    public CoverArtService(
            LibraryStore libraryStore,
            UrlSafety.DnsResolver dnsResolver,
            SafeEgressProxy safeEgressProxy,
            Logger logger
    ) {
        this.libraryStore = Objects.requireNonNull(libraryStore, "libraryStore");
        this.dnsResolver = dnsResolver != null ? dnsResolver : UrlSafety.SYSTEM_DNS;
        this.logger = logger;
        if (safeEgressProxy != null) {
            setLoopbackEgressProxyPort(safeEgressProxy.getPort());
        }
    }

    public void setLoopbackEgressProxyPort(int port) {
        this.egressProxy = port > 0
                ? new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", port))
                : null;
    }

    public boolean hasEgressProxy() {
        return this.egressProxy != null;
    }

    /**
     * Resolves cover art through the 4-stage pipeline and stores a 512x512 PNG under covers/<hash>.png.
     */
    public CoverResult resolveCover(
            String rawTitle,
            String uploaderOrArtist,
            long durationMs,
            List<ThumbnailInfo> thumbnails,
            String fallbackThumbUrl,
            boolean manualRefetch
    ) {
        return resolveCover(
                rawTitle, uploaderOrArtist, durationMs, thumbnails, fallbackThumbUrl, manualRefetch,
                System.currentTimeMillis() + DEFAULT_LOOKUP_BUDGET_MS, new AtomicBoolean(false)
        );
    }

    public CoverResult resolveCover(
            String rawTitle,
            String uploaderOrArtist,
            long durationMs,
            List<ThumbnailInfo> thumbnails,
            String fallbackThumbUrl,
            boolean manualRefetch,
            long deadlineEpochMs,
            AtomicBoolean cancelled
    ) {
        CoverStageResult staged = resolveCoverStaged(
                rawTitle, uploaderOrArtist, durationMs, thumbnails, fallbackThumbUrl,
                manualRefetch, deadlineEpochMs, cancelled
        );
        if (!staged.present()) {
            return CoverResult.EMPTY;
        }
        try {
            Path target = libraryStore.coverFilePath(staged.coverHash());
            if (!Files.isRegularFile(target) && staged.pngBytes() != null) {
                AtomicFileStore.writeBytesAtomic(target, staged.pngBytes());
            }
            return new CoverResult(staged.coverHash(), staged.coverSource());
        } catch (IOException e) {
            if (logger != null) {
                logger.fine("Cover store failed: " + e.getClass().getSimpleName());
            }
            return CoverResult.EMPTY;
        }
    }

    /**
     * Resolves and normalizes cover art in memory WITHOUT writing permanent files yet,
     * allowing YtDlpIngestService to account bytes against the job budget and publish atomically (JB-21 / JB-22).
     */
    public CoverStageResult resolveCoverStaged(
            String rawTitle,
            String uploaderOrArtist,
            long durationMs,
            List<ThumbnailInfo> thumbnails,
            String fallbackThumbUrl,
            boolean manualRefetch,
            long deadlineEpochMs,
            AtomicBoolean cancelled
    ) {
        if (isAborted(deadlineEpochMs, cancelled)) {
            return CoverStageResult.EMPTY;
        }
        // Step 0: yt-dlp official square thumbnail (unless manual refetch wants fresh web search)
        if (!manualRefetch && thumbnails != null) {
            ThumbnailInfo bestSquare = findBestOfficialSquare(thumbnails);
            if (bestSquare != null) {
                Optional<NormalizedImage> img = fetchAndNormalizeImage(bestSquare.url(), deadlineEpochMs, cancelled);
                if (img.isPresent()) {
                    return new CoverStageResult(img.get().sha256(), "yt-dlp-square", img.get().pngBytes());
                }
            }
        }

        if (isAborted(deadlineEpochMs, cancelled)) {
            return CoverStageResult.EMPTY;
        }
        CoverArtMatcher.NormalizedQuery query = CoverArtMatcher.normalizeQuery(rawTitle, uploaderOrArtist);
        boolean skipWebSearch = !manualRefetch && CoverArtMatcher.isUnofficialVersion(rawTitle, uploaderOrArtist);

        if (!skipWebSearch && !query.title().isEmpty()) {
            // Step 1: iTunes Search API (JP -> US)
            Optional<CoverStageResult> itunes = searchItunes(query, durationMs, deadlineEpochMs, cancelled);
            if (itunes.isPresent()) {
                return itunes.get();
            }
            if (isAborted(deadlineEpochMs, cancelled)) {
                return CoverStageResult.EMPTY;
            }
            // Step 2: MusicBrainz v2 + Cover Art Archive
            Optional<CoverStageResult> mb = searchMusicBrainz(query, durationMs, deadlineEpochMs, cancelled);
            if (mb.isPresent()) {
                return mb.get();
            }
        }

        if (isAborted(deadlineEpochMs, cancelled)) {
            return CoverStageResult.EMPTY;
        }
        // Step 3: yt-dlp thumbnail fallback
        String thumbUrl = fallbackThumbUrl;
        if ((thumbUrl == null || thumbUrl.isBlank()) && thumbnails != null && !thumbnails.isEmpty()) {
            thumbUrl = thumbnails.get(thumbnails.size() - 1).url();
        }
        if (thumbUrl != null && !thumbUrl.isBlank()) {
            Optional<NormalizedImage> img = fetchAndNormalizeImage(thumbUrl, deadlineEpochMs, cancelled);
            if (img.isPresent()) {
                return new CoverStageResult(img.get().sha256(), "yt-dlp-thumb", img.get().pngBytes());
            }
        }
        return CoverStageResult.EMPTY;
    }

    /**
     * Manual cover refetch bypassing unofficial-version skip gate.
     */
    public CoverResult refetchWithQuery(String customQuery, String fallbackTitle, String fallbackArtist, long durationMs) {
        return refetchWithQuery(
                customQuery, fallbackTitle, fallbackArtist, durationMs,
                System.currentTimeMillis() + DEFAULT_LOOKUP_BUDGET_MS, new AtomicBoolean(false)
        );
    }

    public CoverResult refetchWithQuery(
            String customQuery,
            String fallbackTitle,
            String fallbackArtist,
            long durationMs,
            long deadlineEpochMs,
            AtomicBoolean cancelled
    ) {
        String qTitle = (customQuery != null && !customQuery.isBlank()) ? customQuery.trim() : fallbackTitle;
        String qArtist = (customQuery != null && !customQuery.isBlank()) ? "" : fallbackArtist;
        return resolveCover(qTitle, qArtist, durationMs, List.of(), "", true, deadlineEpochMs, cancelled);
    }

    private ThumbnailInfo findBestOfficialSquare(List<ThumbnailInfo> thumbnails) {
        ThumbnailInfo best = null;
        int bestArea = -1;
        for (ThumbnailInfo t : thumbnails) {
            if (t == null || t.url() == null || t.url().isBlank()) {
                continue;
            }
            if (CoverArtMatcher.isOfficialSquareThumbnail(t.width(), t.height())) {
                int area = t.width() * t.height();
                if (area > bestArea) {
                    bestArea = area;
                    best = t;
                }
            }
        }
        return best;
    }

    private Optional<CoverStageResult> searchItunes(
            CoverArtMatcher.NormalizedQuery query,
            long targetDurationMs,
            long deadlineEpochMs,
            AtomicBoolean cancelled
    ) {
        String term = query.artist().isEmpty() ? query.title() : (query.artist() + " " + query.title());
        String encodedTerm = URLEncoder.encode(term, StandardCharsets.UTF_8);
        for (String country : List.of("JP", "US")) {
            if (!waitRateLimit(itunesRateLock, true, deadlineEpochMs, cancelled)) {
                return Optional.empty();
            }
            String url = "https://itunes.apple.com/search?term=" + encodedTerm
                    + "&entity=song&limit=5&country=" + country;
            byte[] body = fetchBytesSafe(url, "FuguJukebox/0.1", 512 * 1024, deadlineEpochMs, cancelled);
            if (body == null) {
                if (isAborted(deadlineEpochMs, cancelled)) {
                    return Optional.empty();
                }
                continue;
            }
            try {
                Map<String, Object> root = ExternalJsonParser.parseObject(new String(body, StandardCharsets.UTF_8));
                List<Object> results = ExternalJsonParser.optList(root, "results");
                String bestImageUrl = null;
                double bestScore = -1.0;
                for (Object item : results) {
                    if (!(item instanceof Map<?, ?> rawMap)) continue;
                    @SuppressWarnings("unchecked")
                    Map<String, Object> m = (Map<String, Object>) rawMap;
                    String title = ExternalJsonParser.optString(m, "trackName", "");
                    String artist = ExternalJsonParser.optString(m, "artistName", "");
                    long durMs = (long) ExternalJsonParser.optDouble(m, "trackTimeMillis", 0.0);
                    String art = ExternalJsonParser.optString(m, "artworkUrl100", "");
                    if (art.isEmpty()) continue;
                    String hiRes = art.replace("100x100bb", "600x600bb").replace("100x100", "600x600");
                    CoverArtMatcher.MatchScore score = CoverArtMatcher.scoreCandidate(
                            query, targetDurationMs, new CoverArtMatcher.CoverCandidate(artist, title, durMs, hiRes)
                    );
                    if (score.accepted() && score.similarity() > bestScore) {
                        bestScore = score.similarity();
                        bestImageUrl = hiRes;
                    }
                }
                if (bestImageUrl != null) {
                    Optional<NormalizedImage> img = fetchAndNormalizeImage(bestImageUrl, deadlineEpochMs, cancelled);
                    if (img.isPresent()) {
                        return Optional.of(new CoverStageResult(img.get().sha256(), "itunes-" + country, img.get().pngBytes()));
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return Optional.empty();
    }

    private Optional<CoverStageResult> searchMusicBrainz(
            CoverArtMatcher.NormalizedQuery query,
            long targetDurationMs,
            long deadlineEpochMs,
            AtomicBoolean cancelled
    ) {
        if (!waitRateLimit(mbRateLock, false, deadlineEpochMs, cancelled)) {
            return Optional.empty();
        }
        StringBuilder lucene = new StringBuilder();
        lucene.append("recording:\"").append(escapeLucene(query.title())).append('\"');
        if (!query.artist().isEmpty()) {
            lucene.append(" AND artist:\"").append(escapeLucene(query.artist())).append('\"');
        }
        String encoded = URLEncoder.encode(lucene.toString(), StandardCharsets.UTF_8);
        String url = "https://musicbrainz.org/ws/2/recording/?query=" + encoded + "&fmt=json&limit=5";
        byte[] body = fetchBytesSafe(url, MUSICBRAINZ_USER_AGENT, 512 * 1024, deadlineEpochMs, cancelled);
        if (body == null) {
            return Optional.empty();
        }
        try {
            Map<String, Object> root = ExternalJsonParser.parseObject(new String(body, StandardCharsets.UTF_8));
            List<Object> recordings = ExternalJsonParser.optList(root, "recordings");
            List<String> releaseIds = new ArrayList<>();
            double bestScore = -1.0;
            for (Object item : recordings) {
                if (!(item instanceof Map<?, ?> rawMap)) continue;
                @SuppressWarnings("unchecked")
                Map<String, Object> rec = (Map<String, Object>) rawMap;
                String title = ExternalJsonParser.optString(rec, "title", "");
                long durMs = (long) ExternalJsonParser.optDouble(rec, "length", 0.0);
                String artist = extractMbArtist(rec);
                CoverArtMatcher.MatchScore score = CoverArtMatcher.scoreCandidate(
                        query, targetDurationMs, new CoverArtMatcher.CoverCandidate(artist, title, durMs, "")
                );
                if (!score.accepted() || score.similarity() <= bestScore) {
                    continue;
                }
                List<Object> releases = ExternalJsonParser.optList(rec, "releases");
                List<String> ids = new ArrayList<>();
                for (Object rObj : releases) {
                    if (rObj instanceof Map<?, ?> rm) {
                        @SuppressWarnings("unchecked")
                        String id = ExternalJsonParser.optString((Map<String, Object>) rm, "id", "");
                        if (!id.isEmpty()) { ids.add(id); }
                    }
                }
                if (!ids.isEmpty()) {
                    bestScore = score.similarity();
                    releaseIds = ids;
                }
            }
            for (int i = 0; i < Math.min(3, releaseIds.size()); i++) {
                if (isAborted(deadlineEpochMs, cancelled)) {
                    return Optional.empty();
                }
                String releaseId = releaseIds.get(i);
                String caaUrl = "https://coverartarchive.org/release/" + releaseId + "/front-500";
                Optional<NormalizedImage> img = fetchAndNormalizeImage(caaUrl, deadlineEpochMs, cancelled);
                if (img.isPresent()) {
                    return Optional.of(new CoverStageResult(img.get().sha256(), "musicbrainz-caa", img.get().pngBytes()));
                }
            }
        } catch (Exception ignored) {
        }
        return Optional.empty();
    }

    @SuppressWarnings("unchecked")
    private static String extractMbArtist(Map<String, Object> rec) {
        List<Object> credits = ExternalJsonParser.optList(rec, "artist-credit");
        if (credits.isEmpty()) return "";
        Object first = credits.get(0);
        if (first instanceof Map<?, ?> m) {
            String name = ExternalJsonParser.optString((Map<String, Object>) m, "name", "");
            if (!name.isEmpty()) return name;
            Object artistObj = m.get("artist");
            if (artistObj instanceof Map<?, ?> am) {
                return ExternalJsonParser.optString((Map<String, Object>) am, "name", "");
            }
        }
        return "";
    }

    /**
     * Downloads an image via SSRF-safe proxy & manual redirects, decodes with pre-decode dimension guards,
     * center-crops & scales to 512x512 PNG, and atomically writes to covers/<sha256>.png.
     */
    public Optional<String> fetchNormalizeAndStoreImage(String imageUrl) {
        return fetchNormalizeAndStoreImage(
                imageUrl, System.currentTimeMillis() + DEFAULT_LOOKUP_BUDGET_MS, new AtomicBoolean(false)
        );
    }

    public Optional<String> fetchNormalizeAndStoreImage(String imageUrl, long deadlineEpochMs, AtomicBoolean cancelled) {
        Optional<NormalizedImage> img = fetchAndNormalizeImage(imageUrl, deadlineEpochMs, cancelled);
        if (img.isEmpty()) {
            return Optional.empty();
        }
        try {
            Path target = libraryStore.coverFilePath(img.get().sha256());
            if (!Files.isRegularFile(target)) {
                AtomicFileStore.writeBytesAtomic(target, img.get().pngBytes());
            }
            return Optional.of(img.get().sha256());
        } catch (IOException e) {
            if (logger != null) {
                logger.fine("Cover store failed: " + e.getClass().getSimpleName());
            }
            return Optional.empty();
        }
    }

    private Optional<NormalizedImage> fetchAndNormalizeImage(String imageUrl, long deadlineEpochMs, AtomicBoolean cancelled) {
        byte[] raw = fetchBytesSafe(imageUrl, MUSICBRAINZ_USER_AGENT, MAX_IMAGE_BYTES, deadlineEpochMs, cancelled);
        if (raw == null || raw.length == 0) {
            return Optional.empty();
        }
        try {
            byte[] png = normalizeToSquarePng(raw, TARGET_SIZE_PX);
            if (png == null) {
                return Optional.empty();
            }
            return Optional.of(new NormalizedImage(sha256Hex(png), png));
        } catch (IOException e) {
            if (logger != null) {
                logger.fine("Cover normalization failed: " + e.getClass().getSimpleName());
            }
            return Optional.empty();
        }
    }

    /**
     * Pre-decode dimension & pixel-count guard using ImageReader BEFORE pixel allocation (JB-25),
     * followed by center square crop and bicubic scale to size x size PNG.
     */
    public static byte[] normalizeToSquarePng(byte[] rawBytes, int sizePx) throws IOException {
        if (rawBytes == null || rawBytes.length == 0 || rawBytes.length > MAX_IMAGE_BYTES) {
            return null;
        }
        BufferedImage src;
        try (ImageInputStream iis = ImageIO.createImageInputStream(new ByteArrayInputStream(rawBytes))) {
            if (iis == null) {
                return null;
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(iis);
            if (!readers.hasNext()) {
                return null;
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(iis, true, true);
                int w = reader.getWidth(0);
                int h = reader.getHeight(0);
                if (w <= 0 || h <= 0
                        || w > MAX_DECODE_DIMENSION
                        || h > MAX_DECODE_DIMENSION
                        || (long) w * (long) h > MAX_DECODE_PIXELS) {
                    return null;
                }
                src = reader.read(0);
            } catch (RuntimeException | IOException e) {
                return null;
            } finally {
                reader.dispose();
            }
        }
        if (src == null) {
            return null;
        }
        int w = src.getWidth();
        int h = src.getHeight();
        if (w <= 0 || h <= 0
                || w > MAX_DECODE_DIMENSION
                || h > MAX_DECODE_DIMENSION
                || (long) w * (long) h > MAX_DECODE_PIXELS) {
            return null;
        }
        int side = Math.min(w, h);
        int cropX = (w - side) / 2;
        int cropY = (h - side) / 2;
        BufferedImage cropped = src.getSubimage(cropX, cropY, side, side);

        BufferedImage out = new BufferedImage(sizePx, sizePx, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.drawImage(cropped, 0, 0, sizePx, sizePx, null);
        } finally {
            g.dispose();
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream(32_768);
        if (!ImageIO.write(out, "png", baos)) {
            return null;
        }
        return baos.toByteArray();
    }

    /**
     * SSRF-safe HTTP GET via pinned SafeEgressProxy ONLY (fails closed if proxy absent),
     * with manual redirect re-validation (max 5 hops), shared deadline, cancel token, and strict byte cap.
     */
    public byte[] fetchBytesSafe(String initialUrl, String userAgent, int maxBytes) {
        return fetchBytesSafe(
                initialUrl, userAgent, maxBytes,
                System.currentTimeMillis() + DEFAULT_LOOKUP_BUDGET_MS, new AtomicBoolean(false)
        );
    }

    public byte[] fetchBytesSafe(
            String initialUrl,
            String userAgent,
            int maxBytes,
            long deadlineEpochMs,
            AtomicBoolean cancelled
    ) {
        // Fail closed: NEVER perform direct unpinned DNS fetch when egressProxy is absent!
        Proxy proxy = egressProxy;
        if (proxy == null) {
            return null;
        }
        String currentUrl = initialUrl;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            if (isAborted(deadlineEpochMs, cancelled)) {
                return null;
            }
            UrlSafety.ValidationResult check = UrlSafety.validateUrl(currentUrl, null, dnsResolver);
            if (!check.safe()) {
                return null;
            }
            int timeoutMs = remainingHttpTimeoutMs(deadlineEpochMs);
            if (timeoutMs <= 0) {
                return null;
            }
            HttpURLConnection conn = null;
            try {
                URI uri = check.uri();
                conn = (HttpURLConnection) uri.toURL().openConnection(proxy);
                conn.setInstanceFollowRedirects(false);
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(timeoutMs);
                conn.setReadTimeout(timeoutMs);
                conn.setRequestProperty("User-Agent", userAgent);
                conn.setRequestProperty("Accept", "*/*");
                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String location = conn.getHeaderField("Location");
                    if (location == null || location.isBlank()) {
                        return null;
                    }
                    URI nextUri = uri.resolve(location.trim());
                    currentUrl = nextUri.toString();
                    continue;
                }
                if (code != 200) {
                    return null;
                }
                long contentLen = conn.getContentLengthLong();
                if (contentLen > maxBytes) {
                    return null;
                }
                try (InputStream in = conn.getInputStream()) {
                    return readBounded(in, maxBytes, deadlineEpochMs, cancelled);
                }
            } catch (Exception e) {
                return null;
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        }
        return null;
    }

    private static byte[] readBounded(InputStream in, int maxBytes, long deadlineEpochMs, AtomicBoolean cancelled)
            throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(Math.min(16_384, maxBytes));
        byte[] buf = new byte[8192];
        int total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            if (isAborted(deadlineEpochMs, cancelled)) {
                return null;
            }
            total += n;
            if (total > maxBytes) {
                return null;
            }
            baos.write(buf, 0, n);
        }
        return baos.toByteArray();
    }

    boolean waitRateLimit(Object lock, boolean isItunes, long deadlineEpochMs, AtomicBoolean cancelled) {
        if (isAborted(deadlineEpochMs, cancelled)) {
            return false;
        }
        long targetWakeMs;
        synchronized (lock) {
            long now = System.currentTimeMillis();
            long next = isItunes ? nextItunesMs : nextMbMs;
            long sleepMs = now < next ? (next - now) : 0L;
            if (deadlineEpochMs > 0L && (now + sleepMs) >= deadlineEpochMs) {
                return false;
            }
            long slotBase = Math.max(now, next);
            long interval = isItunes ? ITUNES_INTERVAL_MS : MUSICBRAINZ_INTERVAL_MS;
            if (isItunes) {
                nextItunesMs = slotBase + interval;
            } else {
                nextMbMs = slotBase + interval;
            }
            targetWakeMs = slotBase;
        }
        while (true) {
            if (isAborted(deadlineEpochMs, cancelled)) {
                return false;
            }
            long rem = targetWakeMs - System.currentTimeMillis();
            if (rem <= 0L) {
                return true;
            }
            long step = Math.min(50L, rem);
            if (deadlineEpochMs > 0L) {
                long remDeadline = deadlineEpochMs - System.currentTimeMillis();
                if (remDeadline <= 0L) {
                    return false;
                }
                step = Math.min(step, remDeadline);
            }
            try {
                Thread.sleep(step);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }

    private static int remainingHttpTimeoutMs(long deadlineEpochMs) {
        if (deadlineEpochMs <= 0L) {
            return HTTP_TIMEOUT_MS;
        }
        long rem = deadlineEpochMs - System.currentTimeMillis();
        if (rem <= 0L) {
            return 0;
        }
        return (int) Math.min((long) HTTP_TIMEOUT_MS, rem);
    }

    private static boolean isAborted(long deadlineEpochMs, AtomicBoolean cancelled) {
        if (cancelled != null && cancelled.get()) {
            return true;
        }
        if (Thread.currentThread().isInterrupted()) {
            return true;
        }
        return deadlineEpochMs > 0L && System.currentTimeMillis() >= deadlineEpochMs;
    }

    private static String escapeLucene(String s) {
        return s.replace("\\", " ").replace("\"", " ").trim();
    }

    public static String sha256Hex(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
