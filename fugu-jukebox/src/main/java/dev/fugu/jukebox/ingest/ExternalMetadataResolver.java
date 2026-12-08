package dev.fugu.jukebox.ingest;

import dev.fugu.jukebox.core.ingest.CatalogSearchModels;
import dev.fugu.jukebox.core.ingest.ExternalMusicUrlParser;
import dev.fugu.jukebox.core.ingest.ExternalMusicUrlParser.ClassifiedUrl;
import dev.fugu.jukebox.core.ingest.ExternalMusicUrlParser.ResolvedCollection;
import dev.fugu.jukebox.core.ingest.ExternalMusicUrlParser.SourceKind;
import dev.fugu.jukebox.core.security.SafeEgressProxy;
import dev.fugu.jukebox.core.security.UrlSafety;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * SSRF-hardened metadata resolver for public Spotify & Apple Music URLs.
 * Routes all HTTP traffic through SafeEgressProxy using java.net.http.HttpClient
 * with Redirect.NEVER, manual redirect allowlist re-validation (<= 2 hops),
 * and a strict 2 MiB streaming response body cap.
 */
public final class ExternalMetadataResolver implements AutoCloseable {
    public static final Set<String> ALLOWED_METADATA_HOSTS = Set.of(
            "open.spotify.com",
            "music.apple.com",
            "itunes.apple.com"
    );
    public static final int MAX_BODY_BYTES = 2 * 1024 * 1024;
    public static final int MAX_REDIRECTS = 2;
    private static final int CONNECT_TIMEOUT_SEC = 10;
    private static final long MAX_PER_REQUEST_TIMEOUT_MS = 15_000L;
    private static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";
    private static final String ACCEPT_LANGUAGE = "ja,en;q=0.9";

    public record HttpResponseData(
            int statusCode,
            String locationHeader,
            InputStream bodyStream,
            long contentLength
    ) {
    }

    @FunctionalInterface
    public interface HttpFetcher {
        HttpResponseData get(URI uri, Duration timeout) throws IOException, InterruptedException;
    }

    private static final long WATCHDOG_SLICE_MS = 20L;
    private static final ScheduledThreadPoolExecutor WATCHDOG_EXECUTOR = createWatchdogExecutor();

    private final UrlSafety.DnsResolver dnsResolver;
    private final HttpFetcher fetcher;
    private final HttpClient ownedHttpClient;
    private final AtomicBoolean closed = new AtomicBoolean(false);

    public ExternalMetadataResolver(SafeEgressProxy egressProxy, UrlSafety.DnsResolver dnsResolver) {
        Objects.requireNonNull(egressProxy, "egressProxy");
        int port = egressProxy.getPort();
        if (port <= 0) {
            throw new IllegalArgumentException("egressProxy port must be > 0");
        }
        this.dnsResolver = dnsResolver != null ? dnsResolver : UrlSafety.SYSTEM_DNS;
        this.ownedHttpClient = HttpClient.newBuilder()
                .proxy(ProxySelector.of(new InetSocketAddress("127.0.0.1", port)))
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(CONNECT_TIMEOUT_SEC))
                .build();
        this.fetcher = null;
    }

    public ExternalMetadataResolver(HttpFetcher fetcher, UrlSafety.DnsResolver dnsResolver) {
        this.fetcher = Objects.requireNonNull(fetcher, "fetcher");
        this.dnsResolver = dnsResolver != null ? dnsResolver : UrlSafety.SYSTEM_DNS;
        this.ownedHttpClient = null;
    }

    private static ScheduledThreadPoolExecutor createWatchdogExecutor() {
        ScheduledThreadPoolExecutor exec = new ScheduledThreadPoolExecutor(1, r -> {
            Thread t = new Thread(r, "fugu-jb-ext-meta-watchdog");
            t.setDaemon(true);
            return t;
        });
        exec.setRemoveOnCancelPolicy(true);
        return exec;
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        if (ownedHttpClient != null) {
            ownedHttpClient.close();
        }
    }

    public ResolvedCollection resolve(
            ClassifiedUrl classified,
            int maxItems,
            long deadlineMs,
            ProcessTreeRunner.CancellationToken cancelToken
    ) throws IOException {
        if (classified == null || !classified.isExternalMetadata() || maxItems <= 0) {
            return ResolvedCollection.EMPTY;
        }
        int cap = Math.max(1, Math.min(ExternalMusicUrlParser.MAX_ITEMS_CAP, maxItems));
        String cc = normalizeCountryCode(classified.countryCode());
        return switch (classified.kind()) {
            case SPOTIFY_TRACK -> resolveSpotifyTrack(classified.id(), deadlineMs, cancelToken);
            case SPOTIFY_PLAYLIST -> {
                String html = fetchTextSafe(
                        "https://open.spotify.com/embed/playlist/" + classified.id(),
                        deadlineMs, cancelToken
                );
                yield ExternalMusicUrlParser.parseSpotifyEmbedHtml(html, SourceKind.SPOTIFY_PLAYLIST, classified.id(), cap);
            }
            case SPOTIFY_ALBUM -> {
                String html = fetchTextSafe(
                        "https://open.spotify.com/embed/album/" + classified.id(),
                        deadlineMs, cancelToken
                );
                yield ExternalMusicUrlParser.parseSpotifyEmbedHtml(html, SourceKind.SPOTIFY_ALBUM, classified.id(), cap);
            }
            case APPLE_SONG -> {
                String json = fetchTextSafe(
                        "https://itunes.apple.com/lookup?id=" + classified.id()
                                + "&entity=song&country=" + cc + "&limit=1",
                        deadlineMs, cancelToken
                );
                yield ExternalMusicUrlParser.parseAppleItunesLookupJson(json, SourceKind.APPLE_SONG, 1);
            }
            case APPLE_ALBUM -> {
                int lookupLimit = Math.min(200, cap + 1);
                String json = fetchTextSafe(
                        "https://itunes.apple.com/lookup?id=" + classified.id()
                                + "&entity=song&country=" + cc + "&limit=" + lookupLimit,
                        deadlineMs, cancelToken
                );
                yield ExternalMusicUrlParser.parseAppleItunesLookupJson(json, SourceKind.APPLE_ALBUM, cap);
            }
            case APPLE_PLAYLIST -> {
                String url = "https://music.apple.com/" + cc + "/playlist/x/" + classified.id();
                String html = fetchTextSafe(url, deadlineMs, cancelToken);
                yield ExternalMusicUrlParser.parseApplePlaylistHtml(html, classified.id(), cap);
            }
            case DIRECT -> ResolvedCollection.EMPTY;
        };
    }

    private ResolvedCollection resolveSpotifyTrack(
            String trackId,
            long deadlineMs,
            ProcessTreeRunner.CancellationToken cancelToken
    ) throws IOException {
        String embedHtml = fetchTextSafe(
                "https://open.spotify.com/embed/track/" + trackId,
                deadlineMs, cancelToken
        );
        ResolvedCollection fromEmbed = ExternalMusicUrlParser.parseSpotifyEmbedHtml(
                embedHtml, SourceKind.SPOTIFY_TRACK, trackId, 1
        );
        if (!fromEmbed.tracks().isEmpty()) {
            return fromEmbed;
        }
        if (cancelToken != null && cancelToken.isCancelled()) {
            return ResolvedCollection.EMPTY;
        }
        if (System.currentTimeMillis() >= deadlineMs) {
            throw new YtDlpIngestService.IngestTimeoutException(
                    "Spotify metadata resolution timed out before oEmbed fallback"
            );
        }
        String encodedTrackUrl = URLEncoder.encode(
                "https://open.spotify.com/track/" + trackId,
                StandardCharsets.UTF_8
        );
        String oembedJson = fetchTextSafe(
                "https://open.spotify.com/oembed?url=" + encodedTrackUrl,
                deadlineMs, cancelToken
        );
        return ExternalMusicUrlParser.parseSpotifyOEmbedJson(oembedJson, trackId);
    }

    /**
     * Searches the public Apple Music / iTunes catalog safely through SafeEgressProxy + strict
     * HTTPS:443 exact-host validation with remaining-deadline bounding and 2 MiB response cap.
     */
    public String fetchItunesSearchJson(
            String rawQuery,
            String countryCode,
            int limit,
            long deadlineMs,
            ProcessTreeRunner.CancellationToken cancelToken
    ) throws IOException {
        String clean = CatalogSearchModels.sanitizeSearchQuery(rawQuery);
        if (clean.isEmpty()) {
            return null;
        }
        int cap = Math.max(1, Math.min(CatalogSearchModels.MAX_SEARCH_RESULTS, limit));
        String cc = normalizeCountryCode(countryCode);
        String url = "https://itunes.apple.com/search?term=" + CatalogSearchModels.urlEncode(clean)
                + "&entity=song&media=music&country=" + cc + "&limit=" + cap;
        return fetchTextSafe(url, deadlineMs, cancelToken);
    }

    /**
     * Fetches a URL safely with strict exact-host HTTPS + port-443 + DNS validation, manual redirect
     * re-validation (max 2 hops), remaining-deadline timeout bounding, and 2 MiB body cap.
     */
    String fetchTextSafe(
            String initialUrl,
            long deadlineMs,
            ProcessTreeRunner.CancellationToken cancelToken
    ) throws IOException {
        if (closed.get()) {
            return null;
        }
        String currentUrl = initialUrl;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            if (cancelToken != null && cancelToken.isCancelled()) {
                return null;
            }
            long remMs = deadlineMs - System.currentTimeMillis();
            if (remMs <= 0L) {
                throw new YtDlpIngestService.IngestTimeoutException("External metadata fetch timed out");
            }
            URI uri = validateStrictMetadataUri(currentUrl);
            if (uri == null) {
                return null;
            }
            Duration timeout = Duration.ofMillis(Math.min(remMs, MAX_PER_REQUEST_TIMEOUT_MS));
            HttpResponseData resp;
            try {
                resp = ownedHttpClient != null
                        ? sendAsyncWithDeadlineAndCancel(ownedHttpClient, uri, timeout, deadlineMs, cancelToken)
                        : fetchWithWatchdog(uri, timeout, deadlineMs, cancelToken);
            } catch (YtDlpIngestService.IngestTimeoutException tex) {
                throw tex;
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return null;
            } catch (IOException ioe) {
                if (cancelToken != null && cancelToken.isCancelled()) {
                    return null;
                }
                if ((deadlineMs - System.currentTimeMillis()) <= 0L) {
                    throw new YtDlpIngestService.IngestTimeoutException("External metadata fetch timed out");
                }
                return null;
            }
            if (resp == null) {
                return null;
            }
            int code = resp.statusCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                closeQuietly(resp.bodyStream());
                String loc = resp.locationHeader();
                if (loc == null || loc.isBlank()) {
                    return null;
                }
                try {
                    currentUrl = uri.resolve(loc.trim()).toString();
                } catch (IllegalArgumentException e) {
                    return null;
                }
                continue;
            }
            if (code != 200) {
                closeQuietly(resp.bodyStream());
                return null;
            }
            if (resp.contentLength() > MAX_BODY_BYTES || resp.bodyStream() == null) {
                closeQuietly(resp.bodyStream());
                return null;
            }
            try (InputStream in = resp.bodyStream()) {
                byte[] body = readBounded(in, MAX_BODY_BYTES, deadlineMs, cancelToken);
                if (body == null) {
                    return null;
                }
                return new String(body, StandardCharsets.UTF_8);
            }
        }
        return null;
    }

    private URI validateStrictMetadataUri(String rawUrl) {
        UrlSafety.ValidationResult validation = UrlSafety.validateUrl(rawUrl, ALLOWED_METADATA_HOSTS, dnsResolver);
        if (!validation.safe()) {
            return null;
        }
        URI uri = validation.uri();
        String scheme = uri.getScheme();
        if (scheme == null || !"https".equalsIgnoreCase(scheme)) {
            return null;
        }
        int rawPort = uri.getPort();
        if ((rawPort != -1 && rawPort != 443) || validation.port() != 443) {
            return null;
        }
        String host = validation.host();
        if (host == null) {
            return null;
        }
        String normalizedHost = host.trim();
        if (normalizedHost.endsWith(".")) {
            normalizedHost = normalizedHost.substring(0, normalizedHost.length() - 1);
        }
        normalizedHost = normalizedHost.toLowerCase(Locale.ROOT);
        if (!ALLOWED_METADATA_HOSTS.contains(normalizedHost)) {
            return null;
        }
        return uri;
    }

    private static HttpResponseData sendAsyncWithDeadlineAndCancel(
            HttpClient client,
            URI uri,
            Duration timeout,
            long deadlineMs,
            ProcessTreeRunner.CancellationToken cancelToken
    ) throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder(uri)
                .GET()
                .timeout(timeout)
                .header("User-Agent", USER_AGENT)
                .header("Accept-Language", ACCEPT_LANGUAGE)
                .header("Accept", "text/html,application/xhtml+xml,application/json;q=0.9,*/*;q=0.8")
                .build();
        AtomicBoolean aborted = new AtomicBoolean(false);
        CompletableFuture<HttpResponse<InputStream>> future = client.sendAsync(
                req, HttpResponse.BodyHandlers.ofInputStream()
        );
        future.whenComplete((r, err) -> {
            if (aborted.get() && r != null) {
                closeQuietly(r.body());
            }
        });
        try {
            while (true) {
                if (cancelToken != null && cancelToken.isCancelled()) {
                    abortResponseFuture(aborted, future);
                    return null;
                }
                long remMs = deadlineMs - System.currentTimeMillis();
                if (remMs <= 0L) {
                    abortResponseFuture(aborted, future);
                    throw new YtDlpIngestService.IngestTimeoutException("External metadata fetch timed out");
                }
                long sliceMs = Math.min(WATCHDOG_SLICE_MS, remMs);
                try {
                    HttpResponse<InputStream> resp = future.get(sliceMs, TimeUnit.MILLISECONDS);
                    if (cancelToken != null && cancelToken.isCancelled()) {
                        aborted.set(true);
                        closeQuietly(resp.body());
                        return null;
                    }
                    if (System.currentTimeMillis() >= deadlineMs) {
                        aborted.set(true);
                        closeQuietly(resp.body());
                        throw new YtDlpIngestService.IngestTimeoutException("External metadata fetch timed out");
                    }
                    String location = resp.headers().firstValue("location").orElse("");
                    long contentLength = resp.headers().firstValueAsLong("content-length").orElse(-1L);
                    return new HttpResponseData(resp.statusCode(), location, resp.body(), contentLength);
                } catch (TimeoutException ignored) {
                    // Continue slicing until deadlineMs or cancelToken triggers
                } catch (ExecutionException ee) {
                    if ((deadlineMs - System.currentTimeMillis()) <= 0L) {
                        throw new YtDlpIngestService.IngestTimeoutException("External metadata fetch timed out");
                    }
                    Throwable cause = ee.getCause();
                    if (cause instanceof IOException ioe) {
                        throw ioe;
                    }
                    throw new IOException("HTTP request failed", cause);
                }
            }
        } catch (InterruptedException ie) {
            abortResponseFuture(aborted, future);
            throw ie;
        }
    }

    private static void abortResponseFuture(
            AtomicBoolean aborted,
            CompletableFuture<HttpResponse<InputStream>> future
    ) {
        aborted.set(true);
        future.cancel(true);
        // Close any body that completed in the race window before cancel(true) ran
        future.whenComplete((r, err) -> {
            if (r != null) {
                closeQuietly(r.body());
            }
        });
    }

    private HttpResponseData fetchWithWatchdog(
            URI uri,
            Duration timeout,
            long deadlineMs,
            ProcessTreeRunner.CancellationToken cancelToken
    ) throws IOException, InterruptedException {
        final Object interruptLock = new Object();
        final boolean[] finished = {false};
        final boolean[] watchdogInterrupted = {false};
        AtomicBoolean timedOut = new AtomicBoolean(false);
        AtomicBoolean cancelled = new AtomicBoolean(false);
        Thread caller = Thread.currentThread();
        long initialDelay = Math.min(WATCHDOG_SLICE_MS, Math.max(1L, deadlineMs - System.currentTimeMillis()));
        ScheduledFuture<?> watchdog = WATCHDOG_EXECUTOR.scheduleAtFixedRate(() -> {
            boolean shouldTrigger = false;
            if (cancelToken != null && cancelToken.isCancelled()) {
                shouldTrigger = cancelled.compareAndSet(false, true);
            } else if (System.currentTimeMillis() >= deadlineMs) {
                shouldTrigger = timedOut.compareAndSet(false, true);
            }
            if (shouldTrigger) {
                synchronized (interruptLock) {
                    if (!finished[0]) {
                        watchdogInterrupted[0] = true;
                        caller.interrupt();
                    }
                }
            }
        }, initialDelay, WATCHDOG_SLICE_MS, TimeUnit.MILLISECONDS);
        try {
            HttpResponseData resp = fetcher.get(uri, timeout);
            if (cancelled.get() || (cancelToken != null && cancelToken.isCancelled())) {
                if (resp != null) {
                    closeQuietly(resp.bodyStream());
                }
                return null;
            }
            if (timedOut.get() || System.currentTimeMillis() >= deadlineMs) {
                if (resp != null) {
                    closeQuietly(resp.bodyStream());
                }
                throw new YtDlpIngestService.IngestTimeoutException("External metadata fetch timed out");
            }
            return resp;
        } catch (InterruptedException ie) {
            if (cancelled.get() || (cancelToken != null && cancelToken.isCancelled())) {
                return null;
            }
            if (timedOut.get() || System.currentTimeMillis() >= deadlineMs) {
                throw new YtDlpIngestService.IngestTimeoutException("External metadata fetch timed out");
            }
            throw ie;
        } finally {
            watchdog.cancel(false);
            boolean clearInterrupt;
            synchronized (interruptLock) {
                finished[0] = true;
                clearInterrupt = watchdogInterrupted[0];
            }
            if (clearInterrupt) {
                Thread.interrupted();
            }
        }
    }

    private static byte[] readBounded(
            InputStream in,
            int maxBytes,
            long deadlineMs,
            ProcessTreeRunner.CancellationToken cancelToken
    ) throws IOException {
        if (cancelToken != null && cancelToken.isCancelled()) {
            return null;
        }
        if (System.currentTimeMillis() >= deadlineMs) {
            throw new YtDlpIngestService.IngestTimeoutException("External metadata read timed out");
        }
        final Object interruptLock = new Object();
        final boolean[] finished = {false};
        final boolean[] watchdogInterrupted = {false};
        AtomicBoolean timedOut = new AtomicBoolean(false);
        AtomicBoolean cancelled = new AtomicBoolean(false);
        Thread readerThread = Thread.currentThread();
        long initialDelay = Math.min(WATCHDOG_SLICE_MS, Math.max(1L, deadlineMs - System.currentTimeMillis()));
        ScheduledFuture<?> watchdog = WATCHDOG_EXECUTOR.scheduleAtFixedRate(() -> {
            boolean shouldTrigger = false;
            if (cancelToken != null && cancelToken.isCancelled()) {
                shouldTrigger = cancelled.compareAndSet(false, true);
            } else if (System.currentTimeMillis() >= deadlineMs) {
                shouldTrigger = timedOut.compareAndSet(false, true);
            }
            if (shouldTrigger) {
                synchronized (interruptLock) {
                    if (!finished[0]) {
                        watchdogInterrupted[0] = true;
                        readerThread.interrupt();
                    }
                }
                closeQuietly(in);
            }
        }, initialDelay, WATCHDOG_SLICE_MS, TimeUnit.MILLISECONDS);
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream(16_384);
            byte[] buf = new byte[8192];
            int total = 0;
            int n;
            while ((n = in.read(buf)) != -1) {
                if (cancelled.get() || (cancelToken != null && cancelToken.isCancelled())) {
                    return null;
                }
                if (timedOut.get() || (deadlineMs - System.currentTimeMillis()) <= 0L) {
                    throw new YtDlpIngestService.IngestTimeoutException("External metadata read timed out");
                }
                if (n > 0) {
                    if (total + n > maxBytes) {
                        return null;
                    }
                    total += n;
                    baos.write(buf, 0, n);
                }
            }
            if (cancelled.get() || (cancelToken != null && cancelToken.isCancelled())) {
                return null;
            }
            if (timedOut.get() || System.currentTimeMillis() >= deadlineMs) {
                throw new YtDlpIngestService.IngestTimeoutException("External metadata read timed out");
            }
            return baos.toByteArray();
        } catch (IOException ioe) {
            if (cancelled.get() || (cancelToken != null && cancelToken.isCancelled())) {
                return null;
            }
            if (timedOut.get() || System.currentTimeMillis() >= deadlineMs) {
                throw new YtDlpIngestService.IngestTimeoutException("External metadata read timed out");
            }
            throw ioe;
        } finally {
            watchdog.cancel(false);
            boolean clearInterrupt;
            synchronized (interruptLock) {
                finished[0] = true;
                clearInterrupt = watchdogInterrupted[0];
            }
            if (clearInterrupt) {
                Thread.interrupted();
            }
        }
    }

    private static String normalizeCountryCode(String cc) {
        if (cc != null && cc.length() == 2) {
            String lower = cc.toLowerCase(Locale.ROOT);
            if (lower.charAt(0) >= 'a' && lower.charAt(0) <= 'z'
                    && lower.charAt(1) >= 'a' && lower.charAt(1) <= 'z') {
                return lower;
            }
        }
        return "jp";
    }

    private static void closeQuietly(InputStream in) {
        if (in != null) {
            try {
                in.close();
            } catch (IOException ignored) {
            }
        }
    }
}
