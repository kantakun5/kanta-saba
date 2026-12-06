package dev.fugu.companion.fabric.jukebox;

import dev.fugu.jukebox.core.security.JukeboxToken;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Progressive HTTP Range audio streamer and cover fetcher with strict Bearer-only auth,
 * Redirect.NEVER + same-origin redirect verification (JB-05, JB-07), exponential backoff + jitter (JB-15),
 * bounded streaming disk I/O (8 KiB buffer), strict Range/Content-Range validation,
 * and automatic commit into {@link ClientAudioCache}.
 */
public final class ProgressiveRangeAudioSource {
    public static final int FIRST_CHUNK_BYTES = 64 * 1024;
    public static final int SUBSEQUENT_CHUNK_BYTES = 256 * 1024;
    public static final int MAX_COVER_BYTES = 4 * 1024 * 1024;
    public static final long DEFAULT_MAX_AUDIO_BYTES = 64L * 1024L * 1024L;
    private static final int STREAM_BUFFER_BYTES = 8 * 1024;
    private static final int MAX_REDIRECTS = 3;
    private static final int MAX_RETRIES = 4;
    private static final long BASE_BACKOFF_MS = 180L;
    private static final long MAX_RETRY_AFTER_MS = 5_000L;
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(8);
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(20);
    private static final Pattern CONTENT_RANGE_PATTERN =
            Pattern.compile("^bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern UNSATISFIED_CONTENT_RANGE_PATTERN =
            Pattern.compile("^bytes\\s+\\*/(\\d+)$", Pattern.CASE_INSENSITIVE);

    /** Parsed 206 Partial Content Content-Range header ({@code total == -1} when {@code *}). */
    record ContentRange206(long start, long end, long total) {
        long length() {
            return (end - start) + 1L;
        }
    }

    /** Thrown when an authenticated Jukebox media request encounters a cross-origin redirect (JB-07). */
    public static final class CrossOriginRedirectException extends IOException {
        public CrossOriginRedirectException(String message) {
            super(message);
        }
    }

    /** Handle to an open audio stream (either direct cache hit or progressive Range download). */
    public static final class StreamHandle implements Closeable {
        private final InputStream inputStream;
        private final boolean fromCache;
        private final Runnable cancelAction;
        private final AtomicBoolean closed = new AtomicBoolean(false);

        StreamHandle(InputStream inputStream, boolean fromCache, Runnable cancelAction) {
            this.inputStream = inputStream;
            this.fromCache = fromCache;
            this.cancelAction = cancelAction;
        }

        public InputStream stream() {
            return inputStream;
        }

        public boolean fromCache() {
            return fromCache;
        }

        @Override
        public void close() throws IOException {
            if (closed.compareAndSet(false, true)) {
                try {
                    cancelAction.run();
                } finally {
                    inputStream.close();
                }
            }
        }
    }

    private final ClientAudioCache cache;
    private final HttpClient httpClient;
    private final int firstChunkBytes;
    private final int subsequentChunkBytes;
    private final long maxAudioBytes;

    public ProgressiveRangeAudioSource(ClientAudioCache cache) {
        this(cache, FIRST_CHUNK_BYTES, SUBSEQUENT_CHUNK_BYTES, DEFAULT_MAX_AUDIO_BYTES);
    }

    public ProgressiveRangeAudioSource(ClientAudioCache cache, int firstChunkBytes, int subsequentChunkBytes) {
        this(cache, firstChunkBytes, subsequentChunkBytes, DEFAULT_MAX_AUDIO_BYTES);
    }

    public ProgressiveRangeAudioSource(
            ClientAudioCache cache, int firstChunkBytes, int subsequentChunkBytes, long maxAudioBytes) {
        if (maxAudioBytes <= 0L) {
            throw new IllegalArgumentException("maxAudioBytes must be > 0: " + maxAudioBytes);
        }
        this.cache = cache;
        this.firstChunkBytes = Math.max(1024, firstChunkBytes);
        this.subsequentChunkBytes = Math.max(4096, subsequentChunkBytes);
        this.maxAudioBytes = maxAudioBytes;
        this.httpClient =
                HttpClient.newBuilder()
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .connectTimeout(CONNECT_TIMEOUT)
                        .build();
    }

    /**
     * Validates that a media URI uses an allowed scheme (https, or http ONLY on loopback),
     * contains no userinfo, and contains no forbidden query token (JB-05, JB-07).
     */
    public static URI validateMediaUri(URI uri) throws IOException {
        if (uri == null || !uri.isAbsolute()) {
            throw new IOException("Media URI must be absolute");
        }
        String scheme = uri.getScheme();
        if (scheme == null) {
            throw new IOException("Missing URI scheme");
        }
        String lowerScheme = scheme.toLowerCase(Locale.ROOT);
        if (!"https".equals(lowerScheme) && !"http".equals(lowerScheme)) {
            throw new IOException("Disallowed URI scheme: " + lowerScheme);
        }
        if (uri.getRawUserInfo() != null) {
            throw new IOException("Userinfo disallowed in media URI");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new IOException("Missing host in media URI");
        }
        if ("http".equals(lowerScheme) && !isLoopbackHost(host)) {
            throw new IOException("Non-loopback HTTP disallowed for authenticated Jukebox media");
        }
        String query = uri.getRawQuery();
        if (query != null && containsQueryToken(query)) {
            throw new IOException("Query token parameter is forbidden (header-only Bearer auth)");
        }
        return uri;
    }

    public static boolean isSameOrigin(URI a, URI b) {
        if (a == null || b == null || a.getScheme() == null || b.getScheme() == null) {
            return false;
        }
        String schemeA = a.getScheme().toLowerCase(Locale.ROOT);
        String schemeB = b.getScheme().toLowerCase(Locale.ROOT);
        if (!schemeA.equals(schemeB)) {
            return false;
        }
        String hostA = a.getHost();
        String hostB = b.getHost();
        if (hostA == null || hostB == null || !hostA.equalsIgnoreCase(hostB)) {
            return false;
        }
        return effectivePort(a, schemeA) == effectivePort(b, schemeB);
    }

    public static boolean isLoopbackHost(String rawHost) {
        if (rawHost == null) {
            return false;
        }
        String host = rawHost.trim().toLowerCase(Locale.ROOT);
        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }
        return "127.0.0.1".equals(host) || "localhost".equals(host) || "::1".equals(host) || "0:0:0:0:0:0:0:1".equals(host);
    }

    private static int effectivePort(URI uri, String lowerScheme) {
        int port = uri.getPort();
        if (port > 0) {
            return port;
        }
        return "https".equals(lowerScheme) ? 443 : 80;
    }

    private static boolean containsQueryToken(String rawQuery) {
        String lower = rawQuery.toLowerCase(Locale.ROOT);
        return lower.startsWith("token=") || lower.contains("&token=");
    }

    /**
     * Opens an audio stream for {@code hash}. Uses {@link ClientAudioCache} immediately on hit (0 network bytes),
     * otherwise starts progressive HTTP Range download with Bearer auth and background prefetch.
     */
    public StreamHandle openAudio(String hash, URI audioUri, Supplier<String> tokenSupplier) throws IOException {
        if (hash != null && JukeboxToken.isValidSha256Hex(hash) && cache != null) {
            Optional<Path> cached = cache.getAudioPath(hash);
            if (cached.isPresent()) {
                return new StreamHandle(Files.newInputStream(cached.get()), true, () -> {});
            }
        }
        URI validated = validateMediaUri(audioUri);
        Objects.requireNonNull(tokenSupplier, "tokenSupplier");
        Path tempFile =
                cache != null
                        ? cache.createTempFile("stream-" + (hash != null && hash.length() >= 8 ? hash.substring(0, 8) : "anon"))
                        : Files.createTempFile("fugu-jb-stream-", ".part");
        ProgressiveStream stream =
                new ProgressiveStream(
                        this,
                        cache,
                        hash,
                        validated,
                        tokenSupplier,
                        tempFile,
                        firstChunkBytes,
                        subsequentChunkBytes,
                        maxAudioBytes);
        stream.startPrefetch();
        return new StreamHandle(stream, false, stream::cancel);
    }

    /**
     * Fetches cover PNG bytes with disk cache check, Bearer-only auth, bounded streaming read,
     * and cross-origin redirect refusal.
     */
    public Optional<byte[]> fetchCover(String hash, URI coverUri, Supplier<String> tokenSupplier) throws IOException {
        if (hash != null && JukeboxToken.isValidSha256Hex(hash) && cache != null) {
            Optional<byte[]> cached = cache.getCoverBytes(hash);
            if (cached.isPresent()) {
                return cached;
            }
        }
        URI validated = validateMediaUri(coverUri);
        Objects.requireNonNull(tokenSupplier, "tokenSupplier");
        String lastToken = null;
        for (int attempt = 0; attempt <= MAX_RETRIES; attempt++) {
            String token = tokenSupplier.get();
            if (token == null || token.isBlank()) {
                return Optional.empty();
            }
            HttpResponse<InputStream> resp = sendAuthenticatedGet(validated, token, null);
            int status = resp.statusCode();
            String retryAfter = null;
            boolean shouldRetry = false;
            try (InputStream bodyStream = resp.body()) {
                if (status == 200) {
                    long declaredLen;
                    try {
                        declaredLen = parseContentLength(resp);
                    } catch (IOException ex) {
                        return Optional.empty();
                    }
                    if (declaredLen == 0L || declaredLen > MAX_COVER_BYTES) {
                        return Optional.empty();
                    }
                    byte[] body = readBoundedBytes(bodyStream, MAX_COVER_BYTES);
                    if (body == null || body.length == 0) {
                        return Optional.empty();
                    }
                    if (declaredLen >= 0L && body.length != declaredLen) {
                        return Optional.empty();
                    }
                    if (hash != null && JukeboxToken.isValidSha256Hex(hash) && cache != null) {
                        cache.putCover(hash, body);
                    }
                    return Optional.of(body);
                }
                if (status == 404 || status == 403 || status == 400 || status == 416) {
                    return Optional.empty();
                }
                if (status == 401) {
                    String nextToken = tokenSupplier.get();
                    if (nextToken != null && !nextToken.isBlank() && !nextToken.equals(lastToken) && !nextToken.equals(token)) {
                        lastToken = token;
                        continue;
                    }
                    if (attempt >= 1) {
                        return Optional.empty();
                    }
                }
                if (status == 429 || status == 503 || status >= 500 || status == 401) {
                    if (attempt >= MAX_RETRIES) {
                        return Optional.empty();
                    }
                    retryAfter = resp.headers().firstValue("Retry-After").orElse(null);
                    shouldRetry = true;
                } else {
                    return Optional.empty();
                }
            }
            if (shouldRetry) {
                sleepBackoff(attempt, retryAfter);
            }
        }
        return Optional.empty();
    }

    HttpResponse<InputStream> sendAuthenticatedGet(URI initialUri, String bearerToken, String rangeHeader)
            throws IOException {
        URI current = validateMediaUri(initialUri);
        for (int redirects = 0; redirects <= MAX_REDIRECTS; redirects++) {
            HttpRequest.Builder builder =
                    HttpRequest.newBuilder(current)
                            .timeout(REQUEST_TIMEOUT)
                            .header("Authorization", "Bearer " + bearerToken)
                            .header("Accept-Encoding", "identity")
                            .GET();
            if (rangeHeader != null && !rangeHeader.isBlank()) {
                builder.header("Range", rangeHeader);
            }
            HttpResponse<InputStream> resp;
            try {
                resp = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IOException("HTTP request interrupted", ex);
            }
            int code = resp.statusCode();
            if (isRedirect(code)) {
                closeQuietly(resp.body());
                Optional<String> loc = resp.headers().firstValue("Location");
                if (loc.isEmpty() || loc.get().isBlank()) {
                    throw new IOException("Redirect missing Location header (HTTP " + code + ")");
                }
                URI next;
                try {
                    next = current.resolve(loc.get().trim());
                } catch (IllegalArgumentException ex) {
                    throw new IOException("Malformed redirect Location", ex);
                }
                if (!isSameOrigin(current, next)) {
                    throw new CrossOriginRedirectException(
                            "Refusing to forward Authorization header across cross-origin redirect");
                }
                current = validateMediaUri(next);
                continue;
            }
            return resp;
        }
        throw new IOException("Too many redirects");
    }

    private static boolean isRedirect(int status) {
        return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
    }

    private static void closeQuietly(InputStream in) {
        if (in != null) {
            try {
                in.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static byte[] readBoundedBytes(InputStream in, int maxBytes) throws IOException {
        if (in == null) {
            return null;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(maxBytes, STREAM_BUFFER_BYTES));
        byte[] buf = new byte[STREAM_BUFFER_BYTES];
        int total = 0;
        int n;
        while ((n = in.read(buf)) >= 0) {
            if (n == 0) {
                continue;
            }
            if (total + n > maxBytes) {
                return null;
            }
            out.write(buf, 0, n);
            total += n;
        }
        return out.toByteArray();
    }

    private static long parseContentLength(HttpResponse<?> resp) throws IOException {
        Optional<String> raw = resp.headers().firstValue("Content-Length");
        if (raw.isEmpty() || raw.get().isBlank()) {
            return -1L;
        }
        try {
            long len = Long.parseLong(raw.get().trim());
            if (len < 0L) {
                throw new IOException("Negative Content-Length header: " + len);
            }
            return len;
        } catch (NumberFormatException ex) {
            throw new IOException("Malformed Content-Length header: " + raw.get(), ex);
        }
    }

    private static void sleepBackoff(int attempt, String retryAfterHeader) throws IOException {
        long delayMs = BASE_BACKOFF_MS * (1L << Math.min(attempt, 4));
        long jitter = ThreadLocalRandom.current().nextLong(0L, 140L);
        delayMs += jitter;
        if (retryAfterHeader != null && !retryAfterHeader.isBlank()) {
            try {
                long sec = Long.parseLong(retryAfterHeader.trim());
                if (sec >= 0L) {
                    delayMs = Math.min(MAX_RETRY_AFTER_MS, Math.max(delayMs, sec * 1000L));
                }
            } catch (NumberFormatException ignored) {
            }
        }
        delayMs = Math.min(MAX_RETRY_AFTER_MS, delayMs);
        try {
            Thread.sleep(delayMs);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("Retry backoff interrupted", ex);
        }
    }

    static ContentRange206 parseContentRange206(String header) {
        if (header == null) {
            return null;
        }
        Matcher m = CONTENT_RANGE_PATTERN.matcher(header.trim());
        if (!m.matches()) {
            return null;
        }
        try {
            long start = Long.parseLong(m.group(1));
            long end = Long.parseLong(m.group(2));
            if (start < 0L || end < start) {
                return null;
            }
            if (end - start == Long.MAX_VALUE) {
                return null;
            }
            String totalStr = m.group(3);
            long total;
            if ("*".equals(totalStr)) {
                total = -1L;
            } else {
                total = Long.parseLong(totalStr);
                if (total <= 0L || end >= total) {
                    return null;
                }
            }
            return new ContentRange206(start, end, total);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    static long parseUnsatisfiedContentRange(String header) {
        if (header == null) {
            return -1L;
        }
        Matcher m = UNSATISFIED_CONTENT_RANGE_PATTERN.matcher(header.trim());
        if (!m.matches()) {
            return -1L;
        }
        try {
            long total = Long.parseLong(m.group(1));
            return total > 0L ? total : -1L;
        } catch (NumberFormatException ex) {
            return -1L;
        }
    }

    static long parseTotalLengthFromContentRange(String header) {
        ContentRange206 parsed = parseContentRange206(header);
        if (parsed != null) {
            return parsed.total();
        }
        return parseUnsatisfiedContentRange(header);
    }

    private static final class ProgressiveStream extends InputStream {
        private final ProgressiveRangeAudioSource owner;
        private final ClientAudioCache cache;
        private final String hash;
        private final URI audioUri;
        private final Supplier<String> tokenSupplier;
        private final Path tempFile;
        private final int firstChunkBytes;
        private final int subsequentChunkBytes;
        private final long maxAudioBytes;

        private final Object monitor = new Object();
        private volatile boolean cancelled;
        private volatile InputStream activeResponseStream;
        private boolean eof;
        private boolean completedDownload;
        private IOException failure;
        private long writtenBytes;
        private long readPos;
        private RandomAccessFile reader;
        private Thread prefetchThread;
        private boolean committedToCache;

        ProgressiveStream(
                ProgressiveRangeAudioSource owner,
                ClientAudioCache cache,
                String hash,
                URI audioUri,
                Supplier<String> tokenSupplier,
                Path tempFile,
                int firstChunkBytes,
                int subsequentChunkBytes,
                long maxAudioBytes) {
            this.owner = owner;
            this.cache = cache;
            this.hash = hash;
            this.audioUri = audioUri;
            this.tokenSupplier = tokenSupplier;
            this.tempFile = tempFile;
            this.firstChunkBytes = firstChunkBytes;
            this.subsequentChunkBytes = subsequentChunkBytes;
            this.maxAudioBytes = maxAudioBytes;
        }

        void startPrefetch() {
            Thread t = new Thread(this::runPrefetch, "fugu-jb-range");
            t.setDaemon(true);
            this.prefetchThread = t;
            t.start();
        }

        void cancel() {
            cancelled = true;
            synchronized (monitor) {
                monitor.notifyAll();
            }
            closeQuietly(activeResponseStream);
            Thread t = prefetchThread;
            if (t != null) {
                t.interrupt();
            }
        }

        private void runPrefetch() {
            long offset = 0L;
            long totalSize = -1L;
            boolean first = true;
            boolean finishedCleanly = false;
            byte[] copyBuf = new byte[STREAM_BUFFER_BYTES];
            RandomAccessFile writer = null;
            try {
                writer = new RandomAccessFile(tempFile.toFile(), "rw");
                while (!cancelled) {
                    if (totalSize >= 0L && offset >= totalSize) {
                        if (offset == totalSize && totalSize > 0L) {
                            finishedCleanly = true;
                            break;
                        }
                        throw new IOException(
                                "Invalid audio download state: offset=" + offset + ", totalSize=" + totalSize);
                    }
                    long remainingGlobal = maxAudioBytes - offset;
                    if (remainingGlobal <= 0L) {
                        throw new IOException("Audio download exceeds maxAudioBytes (" + maxAudioBytes + ")");
                    }
                    long requestedChunk = Math.min(first ? firstChunkBytes : subsequentChunkBytes, remainingGlobal);
                    long rangeEnd = offset + requestedChunk - 1L;
                    if (totalSize > 0L && rangeEnd >= totalSize) {
                        rangeEnd = totalSize - 1L;
                    }
                    long maxRequestedBytes = (rangeEnd - offset) + 1L;
                    String rangeHeader = "bytes=" + offset + "-" + rangeEnd;
                    HttpResponse<InputStream> resp = fetchChunkWithRetry(rangeHeader);
                    if (cancelled || resp == null) {
                        if (resp != null) {
                            closeQuietly(resp.body());
                        }
                        break;
                    }

                    int status = resp.statusCode();
                    try (InputStream bodyStream = resp.body()) {
                        this.activeResponseStream = bodyStream;
                        if (cancelled) {
                            break;
                        }
                        if (status == 416) {
                            String crHeader = resp.headers().firstValue("Content-Range").orElse(null);
                            long completeLength = parseUnsatisfiedContentRange(crHeader);
                            if (completeLength > 0L
                                    && completeLength <= maxAudioBytes
                                    && offset == completeLength
                                    && (totalSize < 0L || totalSize == completeLength)) {
                                totalSize = completeLength;
                                finishedCleanly = true;
                                break;
                            }
                            throw new IOException(
                                    "Invalid or premature HTTP 416 at offset " + offset + " (Content-Range=" + crHeader + ")");
                        }

                        if (bodyStream == null) {
                            throw new IOException("Missing HTTP response body stream (HTTP " + status + ")");
                        }

                        if (status == 200) {
                            if (offset != 0L) {
                                throw new IOException("Unexpected HTTP 200 on non-zero Range offset " + offset);
                            }
                            long declaredLen = parseContentLength(resp);
                            if (declaredLen == 0L) {
                                throw new IOException("Empty HTTP 200 audio response");
                            }
                            if (declaredLen > maxAudioBytes) {
                                throw new IOException(
                                        "HTTP 200 Content-Length " + declaredLen + " exceeds maxAudioBytes (" + maxAudioBytes + ")");
                            }
                            long bytesRead = 0L;
                            writer.seek(0L);
                            while (!cancelled) {
                                int n = bodyStream.read(copyBuf);
                                if (n < 0) {
                                    break;
                                }
                                if (n == 0) {
                                    continue;
                                }
                                if (bytesRead + n > maxAudioBytes || (declaredLen >= 0L && bytesRead + n > declaredLen)) {
                                    throw new IOException(
                                            "HTTP 200 audio stream exceeded bound (maxAudioBytes=" + maxAudioBytes + ")");
                                }
                                writer.write(copyBuf, 0, n);
                                bytesRead += n;
                                synchronized (monitor) {
                                    writtenBytes = bytesRead;
                                    monitor.notifyAll();
                                }
                            }
                            if (cancelled) {
                                break;
                            }
                            if (bytesRead <= 0L) {
                                throw new IOException("Empty HTTP 200 audio response");
                            }
                            if (declaredLen >= 0L && bytesRead != declaredLen) {
                                throw new IOException(
                                        "Truncated HTTP 200 audio response: expected " + declaredLen + ", read " + bytesRead);
                            }
                            offset = bytesRead;
                            totalSize = bytesRead;
                            first = false;
                            finishedCleanly = true;
                            break;
                        }

                        if (status == 206) {
                            String crHeader = resp.headers().firstValue("Content-Range").orElse(null);
                            ContentRange206 cr = parseContentRange206(crHeader);
                            if (cr == null) {
                                throw new IOException("HTTP 206 missing or invalid Content-Range: " + crHeader);
                            }
                            if (cr.start() != offset) {
                                throw new IOException(
                                        "HTTP 206 Content-Range start mismatch: expected " + offset + ", got " + cr.start());
                            }
                            long rangeLen = cr.length();
                            if (rangeLen <= 0L || rangeLen > maxRequestedBytes) {
                                throw new IOException(
                                        "HTTP 206 Content-Range length " + rangeLen + " exceeds requested bound " + maxRequestedBytes);
                            }
                            if (offset + rangeLen > maxAudioBytes) {
                                throw new IOException("HTTP 206 range exceeds maxAudioBytes (" + maxAudioBytes + ")");
                            }
                            if (cr.total() >= 0L) {
                                if (cr.total() > maxAudioBytes) {
                                    throw new IOException(
                                            "HTTP 206 declared total " + cr.total() + " exceeds maxAudioBytes (" + maxAudioBytes + ")");
                                }
                                if (totalSize >= 0L && totalSize != cr.total()) {
                                    throw new IOException(
                                            "HTTP 206 inconsistent Content-Range total: expected " + totalSize + ", got " + cr.total());
                                }
                            } else if (totalSize >= 0L) {
                                throw new IOException(
                                        "HTTP 206 Content-Range total missing after known total " + totalSize);
                            }
                            long declaredLen = parseContentLength(resp);
                            if (declaredLen >= 0L && declaredLen != rangeLen) {
                                throw new IOException(
                                        "HTTP 206 Content-Length " + declaredLen + " != Content-Range length " + rangeLen);
                            }

                            long chunkRead = 0L;
                            writer.seek(offset);
                            while (!cancelled) {
                                int n = bodyStream.read(copyBuf);
                                if (n < 0) {
                                    break;
                                }
                                if (n == 0) {
                                    continue;
                                }
                                if (chunkRead + n > rangeLen
                                        || chunkRead + n > maxRequestedBytes
                                        || offset + chunkRead + n > maxAudioBytes) {
                                    throw new IOException(
                                            "HTTP 206 body exceeded bound (rangeLen=" + rangeLen + ", maxRequested=" + maxRequestedBytes + ")");
                                }
                                writer.write(copyBuf, 0, n);
                                chunkRead += n;
                            }
                            if (cancelled) {
                                break;
                            }
                            if (chunkRead != rangeLen) {
                                throw new IOException(
                                        "HTTP 206 body length mismatch: expected " + rangeLen + ", read " + chunkRead);
                            }

                            offset += chunkRead;
                            if (cr.total() >= 0L) {
                                totalSize = cr.total();
                            }
                            first = false;

                            synchronized (monitor) {
                                writtenBytes = offset;
                                monitor.notifyAll();
                            }

                            if (totalSize >= 0L && offset >= totalSize) {
                                finishedCleanly = true;
                                break;
                            }
                            continue;
                        }

                        throw new IOException("Unexpected Jukebox HTTP status: " + status);
                    } finally {
                        this.activeResponseStream = null;
                    }
                }
                writer.close();
                writer = null;
                synchronized (monitor) {
                    if (finishedCleanly) {
                        completedDownload = true;
                    }
                    eof = true;
                    monitor.notifyAll();
                }
            } catch (IOException ex) {
                synchronized (monitor) {
                    if (!cancelled) {
                        failure = ex;
                    }
                    eof = true;
                    monitor.notifyAll();
                }
            } finally {
                this.activeResponseStream = null;
                if (writer != null) {
                    try {
                        writer.close();
                    } catch (IOException ignored) {
                    }
                }
            }
        }

        private HttpResponse<InputStream> fetchChunkWithRetry(String rangeHeader) throws IOException {
            String lastRejectedToken = null;
            for (int attempt = 0; attempt <= MAX_RETRIES; attempt++) {
                if (cancelled) {
                    return null;
                }
                String token = tokenSupplier.get();
                if (token == null || token.isBlank()) {
                    throw new IOException("Missing Jukebox Bearer token");
                }
                HttpResponse<InputStream> resp;
                try {
                    resp = owner.sendAuthenticatedGet(audioUri, token, rangeHeader);
                } catch (CrossOriginRedirectException ex) {
                    throw ex;
                } catch (IOException ex) {
                    if (cancelled || attempt >= MAX_RETRIES) {
                        throw ex;
                    }
                    sleepBackoff(attempt, null);
                    continue;
                }
                if (cancelled) {
                    closeQuietly(resp.body());
                    return null;
                }
                int status = resp.statusCode();
                if (status == 206 || status == 200 || status == 416) {
                    return resp;
                }
                String retryAfter = resp.headers().firstValue("Retry-After").orElse(null);
                closeQuietly(resp.body());
                if (status == 404 || status == 403 || status == 400) {
                    throw new IOException("Non-retryable Jukebox HTTP status: " + status);
                }
                if (status == 401) {
                    String fresh = tokenSupplier.get();
                    if (fresh != null && !fresh.isBlank() && !fresh.equals(token) && !fresh.equals(lastRejectedToken)) {
                        lastRejectedToken = token;
                        continue;
                    }
                    if (attempt >= 1) {
                        throw new IOException("Unauthorized Jukebox token (HTTP 401)");
                    }
                }
                if (status == 429 || status == 503 || status >= 500 || status == 401) {
                    if (attempt >= MAX_RETRIES) {
                        throw new IOException("Jukebox HTTP failed after retries: " + status);
                    }
                    sleepBackoff(attempt, retryAfter);
                    continue;
                }
                throw new IOException("Unexpected Jukebox HTTP status: " + status);
            }
            throw new IOException("Exhausted retries");
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            int n = read(one, 0, 1);
            return n == -1 ? -1 : (one[0] & 0xFF);
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            Objects.checkFromIndexSize(off, len, b.length);
            if (len == 0) {
                return 0;
            }
            long available;
            synchronized (monitor) {
                while (!cancelled && readPos >= writtenBytes && !eof) {
                    try {
                        monitor.wait(250L);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        throw new IOException("Audio stream read interrupted", ex);
                    }
                }
                if (cancelled) {
                    return -1;
                }
                if (readPos >= writtenBytes) {
                    if (failure != null) {
                        throw failure;
                    }
                    return -1;
                }
                available = writtenBytes - readPos;
            }
            if (reader == null) {
                reader = new RandomAccessFile(tempFile.toFile(), "r");
            }
            reader.seek(readPos);
            int toRead = (int) Math.min(len, available);
            int n = reader.read(b, off, toRead);
            if (n > 0) {
                readPos += n;
            }
            return n;
        }

        @Override
        public void close() throws IOException {
            cancel();
            if (reader != null) {
                try {
                    reader.close();
                } finally {
                    reader = null;
                }
            }
            Thread t = prefetchThread;
            if (t != null && t != Thread.currentThread()) {
                try {
                    t.join(1500L);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
            boolean canCommit;
            synchronized (monitor) {
                canCommit =
                        !committedToCache
                                && completedDownload
                                && failure == null
                                && writtenBytes > 0L
                                && cache != null
                                && hash != null
                                && JukeboxToken.isValidSha256Hex(hash)
                                && Files.isRegularFile(tempFile);
                if (canCommit) {
                    committedToCache = true;
                }
            }
            if (canCommit) {
                try {
                    cache.commitTempAudio(hash, tempFile);
                    return;
                } catch (IOException ignored) {
                }
            }
            try {
                Files.deleteIfExists(tempFile);
            } catch (IOException ignored) {
            }
        }
    }
}
