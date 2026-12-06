package dev.fugu.media.gateway;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.SecureDirectoryStream;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributeView;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * Authenticated, range-capable, symlink-safe Jukebox audio & cover handler (JB-05, JB-06, JB-07,
 * JB-15, JB-33, JB-34).
 *
 * <p>Routes:
 * <ul>
 *   <li>{@code GET|HEAD /v1/jukebox/audio/{hash}} -> {@code <root>/audio/<hash>.ogg} (or {@code .flac})
 *   <li>{@code GET|HEAD /v1/jukebox/cover/{hash}} -> {@code <root>/covers/<hash>.png}
 * </ul>
 */
public final class JukeboxMediaHandler implements HttpHandler {
    private static final String AUDIO_PREFIX = "/v1/jukebox/audio/";
    private static final String COVER_PREFIX = "/v1/jukebox/cover/";
    static final int STREAM_BUFFER_BYTES = 64 * 1024;
    public static final int DEFAULT_RATE_MAX_PER_WINDOW = 60;
    public static final long DEFAULT_RATE_WINDOW_MS = 10_000L;
    public static final int DEFAULT_MAX_ACTIVE_PER_SUBJECT = 3;
    public static final int DEFAULT_MAX_ACTIVE_GLOBAL = 16;
    public static final long DEFAULT_REQUEST_DEADLINE_MS = 30_000L;

    private static final ScheduledExecutorService FALLBACK_DEADLINE_SCHEDULER =
            createDeadlineScheduler("fugu-jukebox-deadline-default");
    private static final OpenOption OPTIONAL_NOSHARE_DELETE = resolveNoShareDeleteOption();

    private final Path jukeboxRoot;
    private final byte[] derivedKey;
    private final String deploymentId;
    private final TokenRateGate subjectRateGate;
    private final int maxActivePerSubject;
    private final int maxActiveGlobal;
    private final Semaphore globalActiveStreams;
    private final ConcurrentHashMap<String, AtomicInteger> subjectActiveStreams =
            new ConcurrentHashMap<>();
    private final LongSupplier nowEpochSec;
    private final LongSupplier nowMillis;
    private final long maxChunkBytes;
    private final long requestDeadlineMs;
    private final ScheduledExecutorService deadlineScheduler;
    private final AtomicLong deadlineAborts = new AtomicLong();
    private volatile Runnable beforeStreamHook;

    public JukeboxMediaHandler(Path jukeboxRoot, String masterSecret, String deploymentId) {
        this(jukeboxRoot, masterSecret, deploymentId, DEFAULT_REQUEST_DEADLINE_MS);
    }

    public JukeboxMediaHandler(
            Path jukeboxRoot, String masterSecret, String deploymentId, long requestDeadlineMs) {
        this(
                jukeboxRoot,
                masterSecret,
                deploymentId,
                requestDeadlineMs,
                FALLBACK_DEADLINE_SCHEDULER);
    }

    JukeboxMediaHandler(
            Path jukeboxRoot,
            String masterSecret,
            String deploymentId,
            long requestDeadlineMs,
            ScheduledExecutorService deadlineScheduler) {
        this(
                jukeboxRoot,
                JukeboxReadToken.deriveKey(masterSecret),
                deploymentId,
                DEFAULT_RATE_MAX_PER_WINDOW,
                DEFAULT_RATE_WINDOW_MS,
                DEFAULT_MAX_ACTIVE_PER_SUBJECT,
                DEFAULT_MAX_ACTIVE_GLOBAL,
                HttpRangeParser.DEFAULT_MAX_CHUNK_BYTES,
                () -> System.currentTimeMillis() / 1000L,
                System::currentTimeMillis,
                requestDeadlineMs,
                deadlineScheduler);
    }

    JukeboxMediaHandler(
            Path jukeboxRoot,
            byte[] derivedKey,
            String deploymentId,
            int rateMaxPerWindow,
            long rateWindowMs,
            int maxActivePerSubject,
            int maxActiveGlobal,
            long maxChunkBytes,
            LongSupplier nowEpochSec,
            LongSupplier nowMillis) {
        this(
                jukeboxRoot,
                derivedKey,
                deploymentId,
                rateMaxPerWindow,
                rateWindowMs,
                maxActivePerSubject,
                maxActiveGlobal,
                maxChunkBytes,
                nowEpochSec,
                nowMillis,
                DEFAULT_REQUEST_DEADLINE_MS,
                FALLBACK_DEADLINE_SCHEDULER);
    }

    JukeboxMediaHandler(
            Path jukeboxRoot,
            byte[] derivedKey,
            String deploymentId,
            int rateMaxPerWindow,
            long rateWindowMs,
            int maxActivePerSubject,
            int maxActiveGlobal,
            long maxChunkBytes,
            LongSupplier nowEpochSec,
            LongSupplier nowMillis,
            long requestDeadlineMs,
            ScheduledExecutorService deadlineScheduler) {
        if (requestDeadlineMs <= 0L) {
            throw new IllegalArgumentException("requestDeadlineMs must be positive");
        }
        this.jukeboxRoot = Objects.requireNonNull(jukeboxRoot, "jukeboxRoot").toAbsolutePath().normalize();
        this.derivedKey = Objects.requireNonNull(derivedKey, "derivedKey").clone();
        this.deploymentId = Objects.requireNonNull(deploymentId, "deploymentId");
        this.subjectRateGate = new TokenRateGate(rateMaxPerWindow, rateWindowMs);
        this.maxActivePerSubject = Math.max(1, maxActivePerSubject);
        this.maxActiveGlobal = Math.max(1, maxActiveGlobal);
        this.globalActiveStreams = new Semaphore(this.maxActiveGlobal, true);
        this.maxChunkBytes = Math.max(1L, maxChunkBytes);
        this.nowEpochSec = Objects.requireNonNull(nowEpochSec, "nowEpochSec");
        this.nowMillis = Objects.requireNonNull(nowMillis, "nowMillis");
        this.requestDeadlineMs = requestDeadlineMs;
        this.deadlineScheduler =
                deadlineScheduler != null ? deadlineScheduler : FALLBACK_DEADLINE_SCHEDULER;
    }

    static ScheduledExecutorService createDeadlineScheduler(String threadName) {
        ScheduledThreadPoolExecutor scheduler =
                new ScheduledThreadPoolExecutor(
                        1,
                        r -> {
                            Thread t = new Thread(r, threadName);
                            t.setDaemon(true);
                            return t;
                        });
        scheduler.setRemoveOnCancelPolicy(true);
        return scheduler;
    }

    long requestDeadlineMs() {
        return requestDeadlineMs;
    }

    long deadlineAbortCount() {
        return deadlineAborts.get();
    }

    /** Test hook invoked right before streaming response body chunks (null in production). */
    void setBeforeStreamHook(Runnable hook) {
        this.beforeStreamHook = hook;
    }

    int activeGlobalStreams() {
        return maxActiveGlobal - globalActiveStreams.availablePermits();
    }

    int activeSubjectStreams(String subject) {
        AtomicInteger c = subjectActiveStreams.get(subject);
        return c == null ? 0 : c.get();
    }

    @Override
    public void handle(HttpExchange ex) throws IOException {
        try {
            handleInternal(ex);
        } finally {
            ex.close();
        }
    }

    private void handleInternal(HttpExchange ex) throws IOException {
        String method = ex.getRequestMethod();
        boolean head = "HEAD".equalsIgnoreCase(method);
        if (!head && !"GET".equalsIgnoreCase(method)) {
            ex.getResponseHeaders().set("Allow", "GET, HEAD");
            writeJson(ex, head, 405, "{\"ok\":false,\"code\":\"METHOD\"}");
            return;
        }
        URI uri = ex.getRequestURI();
        if (hasQueryToken(uri)) {
            writeJson(ex, head, 401, "{\"ok\":false,\"code\":\"QUERY_TOKEN_FORBIDDEN\"}");
            return;
        }
        String rawPath = uri.getRawPath();
        if (rawPath == null) {
            writeJson(ex, head, 404, "{\"ok\":false,\"code\":\"NOT_FOUND\"}");
            return;
        }
        String kind;
        String hash;
        if (rawPath.startsWith(AUDIO_PREFIX)) {
            kind = JukeboxReadToken.KIND_AUDIO;
            hash = rawPath.substring(AUDIO_PREFIX.length());
        } else if (rawPath.startsWith(COVER_PREFIX)) {
            kind = JukeboxReadToken.KIND_COVER;
            hash = rawPath.substring(COVER_PREFIX.length());
        } else {
            writeJson(ex, head, 404, "{\"ok\":false,\"code\":\"NOT_FOUND\"}");
            return;
        }
        if (!JukeboxReadToken.isValidHash(hash)) {
            writeJson(ex, head, 400, "{\"ok\":false,\"code\":\"BAD_HASH\"}");
            return;
        }
        Headers reqHeaders = ex.getRequestHeaders();
        List<String> authHeaders = reqHeaders.get("Authorization");
        if (authHeaders == null || authHeaders.size() != 1) {
            writeJson(ex, head, 401, "{\"ok\":false,\"code\":\"NO_TOKEN\"}");
            return;
        }
        String auth = authHeaders.get(0);
        if (auth == null || !auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
            writeJson(ex, head, 401, "{\"ok\":false,\"code\":\"NO_TOKEN\"}");
            return;
        }
        String token = auth.substring(7).trim();
        JukeboxReadToken.Result parsed =
                JukeboxReadToken.verify(
                        derivedKey,
                        token,
                        deploymentId,
                        hash,
                        kind,
                        nowEpochSec.getAsLong());
        if (!parsed.ok()) {
            String err = parsed.error().orElse("bad_token");
            writeJson(ex, head, 401, "{\"ok\":false,\"code\":\"" + err + "\"}");
            return;
        }
        String subject = parsed.claims().orElseThrow().subject();
        if (!subjectRateGate.allow(subject, nowMillis.getAsLong())) {
            ex.getResponseHeaders().set("Retry-After", "1");
            writeJson(ex, head, 429, "{\"ok\":false,\"code\":\"RATE_LIMIT\"}");
            return;
        }
        if (!tryAcquireSubjectSlot(subject)) {
            ex.getResponseHeaders().set("Retry-After", "1");
            writeJson(ex, head, 429, "{\"ok\":false,\"code\":\"SUBJECT_BUSY\"}");
            return;
        }
        if (!globalActiveStreams.tryAcquire()) {
            releaseSubjectSlot(subject);
            ex.getResponseHeaders().set("Retry-After", "1");
            writeJson(ex, head, 429, "{\"ok\":false,\"code\":\"GLOBAL_BUSY\"}");
            return;
        }
        try {
            serveMedia(ex, head, kind, hash, reqHeaders);
        } finally {
            globalActiveStreams.release();
            releaseSubjectSlot(subject);
        }
    }

    private void serveMedia(
            HttpExchange ex, boolean head, String kind, String hash, Headers reqHeaders)
            throws IOException {
        OpenOutcome opened = openMediaFile(jukeboxRoot, kind, hash);
        if (opened.status() != 200) {
            writeJson(
                    ex,
                    head,
                    opened.status(),
                    "{\"ok\":false,\"code\":\"" + opened.errorCode() + "\"}");
            return;
        }
        String etag = "\"" + hash + "\"";
        try (FileChannel channel = opened.channel()) {
            long fileSize = channel.size();
            HttpRangeParser.Result rangeResult =
                    HttpRangeParser.parse(
                            reqHeaders.get("Range"),
                            reqHeaders.get("If-Range"),
                            etag,
                            fileSize,
                            maxChunkBytes);
            switch (rangeResult.kind()) {
                case PRECONDITION_FAILED -> {
                    ex.getResponseHeaders().set("ETag", etag);
                    ex.getResponseHeaders().set("Accept-Ranges", "bytes");
                    writeJson(ex, head, 412, "{\"ok\":false,\"code\":\"PRECONDITION_FAILED\"}");
                    return;
                }
                case BAD_REQUEST -> {
                    ex.getResponseHeaders().set("ETag", etag);
                    ex.getResponseHeaders().set("Accept-Ranges", "bytes");
                    writeJson(
                            ex,
                            head,
                            400,
                            "{\"ok\":false,\"code\":\"" + rangeResult.errorCode() + "\"}");
                    return;
                }
                case RANGE_NOT_SATISFIABLE -> {
                    ex.getResponseHeaders().set("Content-Range", rangeResult.contentRangeHeader());
                    ex.getResponseHeaders().set("Accept-Ranges", "bytes");
                    ex.getResponseHeaders().set("ETag", etag);
                    writeJson(
                            ex,
                            head,
                            416,
                            "{\"ok\":false,\"code\":\"RANGE_NOT_SATISFIABLE\"}");
                    return;
                }
                case FULL, PARTIAL -> {
                    // Proceed below.
                }
            }
            HttpRangeParser.ByteRange range = rangeResult.range();
            int status = rangeResult.kind() == HttpRangeParser.Kind.PARTIAL ? 206 : 200;
            Headers rsp = ex.getResponseHeaders();
            applySecurityHeaders(rsp);
            rsp.set("Content-Type", opened.contentType());
            rsp.set("Accept-Ranges", "bytes");
            rsp.set("ETag", etag);
            if (status == 206) {
                rsp.set("Content-Range", range.contentRangeHeader());
            }
            long contentLength = range.contentLength();
            if (head) {
                rsp.set("Content-Length", Long.toString(contentLength));
                ex.sendResponseHeaders(status, -1);
                return;
            }
            long startWallMs = nowMillis.getAsLong();
            long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(requestDeadlineMs);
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
                                    if (timedOut.compareAndSet(false, true)) {
                                        deadlineAborts.incrementAndGet();
                                    }
                                    closeQuietly(channel);
                                    closeExchangeQuietly(ex);
                                }
                            },
                            requestDeadlineMs,
                            TimeUnit.MILLISECONDS);
            try {
                Runnable hook = beforeStreamHook;
                if (hook != null) {
                    hook.run();
                }
                if (isDeadlineExceeded(timedOut, deadlineNanos, startWallMs, requestDeadlineMs, nowMillis)) {
                    synchronized (closeLock) {
                        if (timedOut.compareAndSet(false, true)) {
                            deadlineAborts.incrementAndGet();
                        }
                        closeExchangeQuietly(ex);
                    }
                    return;
                }
                ex.sendResponseHeaders(status, contentLength);
                streamRangeWithDeadline(
                        ex,
                        channel,
                        range.start(),
                        contentLength,
                        deadlineNanos,
                        startWallMs,
                        requestDeadlineMs,
                        nowMillis,
                        timedOut,
                        closeLock,
                        deadlineAborts);
            } finally {
                synchronized (closeLock) {
                    completed.set(true);
                }
                watchdog.cancel(false);
            }
        } catch (IOException ioe) {
            // Client disconnect, deadline abort, or stream I/O failure: swallow cleanly so
            // channels, exchanges, and semaphores always release.
        }
    }

    static void streamRangeWithDeadline(
            HttpExchange ex,
            FileChannel channel,
            long startOffset,
            long length,
            long deadlineNanos,
            long startWallMs,
            long requestDeadlineMs,
            LongSupplier nowMillis,
            AtomicBoolean timedOut,
            Object closeLock,
            AtomicLong abortCounter)
            throws IOException {
        int bufSize = (int) Math.min(STREAM_BUFFER_BYTES, Math.max(1L, length));
        byte[] buf = new byte[bufSize];
        ByteBuffer bb = ByteBuffer.wrap(buf);
        long pos = startOffset;
        long remaining = length;
        try (OutputStream target = ex.getResponseBody()) {
            while (remaining > 0L) {
                if (isDeadlineExceeded(
                        timedOut, deadlineNanos, startWallMs, requestDeadlineMs, nowMillis)) {
                    synchronized (closeLock) {
                        if (timedOut.compareAndSet(false, true) && abortCounter != null) {
                            abortCounter.incrementAndGet();
                        }
                        closeExchangeQuietly(ex);
                    }
                    throw new IOException("Stream request deadline exceeded");
                }
                int toRead = (int) Math.min(buf.length, remaining);
                bb.clear();
                bb.limit(toRead);
                int read = channel.read(bb, pos);
                if (read < 0) {
                    throw new IOException("Unexpected EOF");
                }
                if (read == 0) {
                    continue;
                }
                target.write(buf, 0, read);
                pos += read;
                remaining -= read;
                if (remaining > 0L
                        && isDeadlineExceeded(
                                timedOut,
                                deadlineNanos,
                                startWallMs,
                                requestDeadlineMs,
                                nowMillis)) {
                    synchronized (closeLock) {
                        if (timedOut.compareAndSet(false, true) && abortCounter != null) {
                            abortCounter.incrementAndGet();
                        }
                        closeExchangeQuietly(ex);
                    }
                    throw new IOException("Stream request deadline exceeded");
                }
            }
        }
    }

    static boolean isDeadlineExceeded(
            AtomicBoolean timedOut,
            long deadlineNanos,
            long startWallMs,
            long requestDeadlineMs,
            LongSupplier nowMillis) {
        if (timedOut.get()) {
            return true;
        }
        if (System.nanoTime() - deadlineNanos >= 0L) {
            return true;
        }
        return nowMillis.getAsLong() - startWallMs > requestDeadlineMs;
    }

    record OpenOutcome(int status, String errorCode, String contentType, FileChannel channel) {
        static OpenOutcome ok(String contentType, FileChannel channel) {
            return new OpenOutcome(200, null, contentType, channel);
        }

        static OpenOutcome fail(int status, String code) {
            return new OpenOutcome(status, code, null, null);
        }
    }

    private record VerifiedSegment(
            Path path, Path expectedReal, BasicFileAttributes preAttrs, boolean isLeaf) {}

    static OpenOutcome openMediaFile(Path root, String kind, String hash) {
        if (!JukeboxReadToken.isValidHash(hash)) {
            return OpenOutcome.fail(400, "BAD_HASH");
        }
        if (JukeboxReadToken.KIND_AUDIO.equals(kind)) {
            OpenOutcome ogg = openSafeRegularFile(root, "audio", hash + ".ogg", "audio/ogg");
            if (ogg.status() != 404) {
                return ogg;
            }
            return openSafeRegularFile(root, "audio", hash + ".flac", "audio/flac");
        }
        if (JukeboxReadToken.KIND_COVER.equals(kind)) {
            return openSafeRegularFile(root, "covers", hash + ".png", "image/png");
        }
        return OpenOutcome.fail(404, "NOT_FOUND");
    }

    static OpenOutcome openSafeRegularFile(
            Path root, String subDirName, String fileName, String contentType) {
        return openSafeRegularFile(root, List.of(subDirName, fileName), contentType);
    }

    /**
     * Opens a regular file strictly inside {@code root} along {@code relativeSegments} without
     * following symbolic links or Windows NTFS junctions.
     *
     * <p>Prefers {@link SecureDirectoryStream} (descriptor-relative {@code O_NOFOLLOW}) where the
     * filesystem supports it. Otherwise validates every segment with {@link
     * LinkOption#NOFOLLOW_LINKS}, opens the {@link FileChannel} with {@link
     * LinkOption#NOFOLLOW_LINKS} (plus {@link ExtendedOpenOption#NOSHARE_DELETE} when supported,
     * never falling back to a link-following open), and verifies pre/post attributes, {@code
     * fileKey()}, timestamps, real paths, and opened {@code channel.size()}.
     */
    static OpenOutcome openSafeRegularFile(
            Path root, List<String> relativeSegments, String contentType) {
        if (root == null || relativeSegments == null || relativeSegments.isEmpty()) {
            return OpenOutcome.fail(403, "PATH_ESCAPE");
        }
        for (String seg : relativeSegments) {
            if (!isSafeSingleSegment(seg)) {
                return OpenOutcome.fail(403, "PATH_ESCAPE");
            }
        }
        try {
            Path rootNormalized = root.toAbsolutePath().normalize();
            if (!Files.exists(rootNormalized, LinkOption.NOFOLLOW_LINKS)) {
                return OpenOutcome.fail(404, "NOT_FOUND");
            }
            if (Files.isSymbolicLink(rootNormalized)) {
                return OpenOutcome.fail(403, "SYMLINK_REJECTED");
            }
            BasicFileAttributes rootLinkAttrs =
                    Files.readAttributes(
                            rootNormalized, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!rootLinkAttrs.isDirectory()
                    || rootLinkAttrs.isSymbolicLink()
                    || rootLinkAttrs.isOther()) {
                return OpenOutcome.fail(403, "SYMLINK_REJECTED");
            }
            Path rootReal = rootNormalized.toRealPath();
            BasicFileAttributes rootRealAttrs =
                    Files.readAttributes(
                            rootReal, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!rootRealAttrs.isDirectory()
                    || rootRealAttrs.isSymbolicLink()
                    || rootRealAttrs.isOther()
                    || !fileKeysCompatible(rootLinkAttrs.fileKey(), rootRealAttrs.fileKey())) {
                return OpenOutcome.fail(403, "SYMLINK_REJECTED");
            }

            try (DirectoryStream<Path> rootStream = Files.newDirectoryStream(rootReal)) {
                if (rootStream instanceof SecureDirectoryStream<Path> secureRoot) {
                    return openViaSecureDirectoryStream(
                            secureRoot, rootReal, relativeSegments, contentType);
                }
            }
            return openViaNoFollowSegments(
                    rootNormalized, rootReal, rootRealAttrs, relativeSegments, contentType);
        } catch (NoSuchFileException missing) {
            return OpenOutcome.fail(404, "NOT_FOUND");
        } catch (UnsupportedOperationException unsupported) {
            // Fail closed whenever NOFOLLOW open is unavailable.
            return OpenOutcome.fail(403, "SYMLINK_REJECTED");
        } catch (FileSystemException fse) {
            return OpenOutcome.fail(403, "SYMLINK_REJECTED");
        } catch (IOException ex) {
            return OpenOutcome.fail(500, "READ_FAIL");
        }
    }

    private static OpenOutcome openViaSecureDirectoryStream(
            SecureDirectoryStream<Path> secureRoot,
            Path rootReal,
            List<String> relativeSegments,
            String contentType)
            throws IOException {
        BasicFileAttributes rootFdAttrs =
                secureRoot.getFileAttributeView(BasicFileAttributeView.class).readAttributes();
        if (!rootFdAttrs.isDirectory()
                || rootFdAttrs.isSymbolicLink()
                || rootFdAttrs.isOther()) {
            return OpenOutcome.fail(403, "SYMLINK_REJECTED");
        }
        List<SecureDirectoryStream<Path>> openedDirs = new ArrayList<>();
        try {
            SecureDirectoryStream<Path> currentDir = secureRoot;
            Path expectedPath = rootReal;
            for (int i = 0; i < relativeSegments.size() - 1; i++) {
                String dirName = relativeSegments.get(i);
                Path rel = Path.of(dirName);
                expectedPath = expectedPath.resolve(dirName);
                BasicFileAttributes preDir;
                try {
                    preDir =
                            currentDir
                                    .getFileAttributeView(
                                            rel,
                                            BasicFileAttributeView.class,
                                            LinkOption.NOFOLLOW_LINKS)
                                    .readAttributes();
                } catch (NoSuchFileException missing) {
                    return OpenOutcome.fail(404, "NOT_FOUND");
                }
                if (!preDir.isDirectory() || preDir.isSymbolicLink() || preDir.isOther()) {
                    return OpenOutcome.fail(403, "SYMLINK_REJECTED");
                }
                SecureDirectoryStream<Path> nextDir;
                try {
                    nextDir = currentDir.newDirectoryStream(rel, LinkOption.NOFOLLOW_LINKS);
                } catch (NoSuchFileException missing) {
                    return OpenOutcome.fail(404, "NOT_FOUND");
                } catch (FileSystemException rejected) {
                    return OpenOutcome.fail(403, "SYMLINK_REJECTED");
                }
                openedDirs.add(nextDir);
                BasicFileAttributes nextSelf =
                        nextDir.getFileAttributeView(BasicFileAttributeView.class).readAttributes();
                if (!nextSelf.isDirectory()
                        || nextSelf.isSymbolicLink()
                        || nextSelf.isOther()
                        || !fileKeysCompatible(preDir.fileKey(), nextSelf.fileKey())) {
                    return OpenOutcome.fail(403, "SYMLINK_REJECTED");
                }
                currentDir = nextDir;
            }
            String leafName = relativeSegments.get(relativeSegments.size() - 1);
            Path leafRel = Path.of(leafName);
            Path expectedLeafPath = expectedPath.resolve(leafName);
            BasicFileAttributes preLeaf;
            try {
                preLeaf =
                        currentDir
                                .getFileAttributeView(
                                        leafRel,
                                        BasicFileAttributeView.class,
                                        LinkOption.NOFOLLOW_LINKS)
                                .readAttributes();
            } catch (NoSuchFileException missing) {
                return OpenOutcome.fail(404, "NOT_FOUND");
            }
            if (!preLeaf.isRegularFile() || preLeaf.isSymbolicLink() || preLeaf.isOther()) {
                return OpenOutcome.fail(403, "SYMLINK_REJECTED");
            }
            SeekableByteChannel rawChannel;
            try {
                rawChannel =
                        currentDir.newByteChannel(
                                leafRel,
                                Set.of(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS));
            } catch (NoSuchFileException missing) {
                return OpenOutcome.fail(404, "NOT_FOUND");
            } catch (FileSystemException | UnsupportedOperationException rejected) {
                return OpenOutcome.fail(403, "SYMLINK_REJECTED");
            }
            if (!(rawChannel instanceof FileChannel channel)) {
                closeQuietly(rawChannel);
                return OpenOutcome.fail(403, "SYMLINK_REJECTED");
            }
            boolean safe = false;
            try {
                BasicFileAttributes postLeaf =
                        currentDir
                                .getFileAttributeView(
                                        leafRel,
                                        BasicFileAttributeView.class,
                                        LinkOption.NOFOLLOW_LINKS)
                                .readAttributes();
                long openedSize = channel.size();
                if (!attributesConsistent(preLeaf, postLeaf, openedSize)) {
                    return OpenOutcome.fail(403, "SYMLINK_REJECTED");
                }
                Path leafReal = expectedLeafPath.toRealPath();
                if (!leafReal.startsWith(rootReal) || !leafReal.equals(expectedLeafPath)) {
                    return OpenOutcome.fail(403, "PATH_ESCAPE");
                }
                safe = true;
                return OpenOutcome.ok(contentType, channel);
            } finally {
                if (!safe) {
                    closeQuietly(channel);
                }
            }
        } finally {
            for (int i = openedDirs.size() - 1; i >= 0; i--) {
                closeQuietly(openedDirs.get(i));
            }
        }
    }

    private static OpenOutcome openViaNoFollowSegments(
            Path rootNormalized,
            Path rootReal,
            BasicFileAttributes rootRealAttrs,
            List<String> relativeSegments,
            String contentType)
            throws IOException {
        List<VerifiedSegment> preSegments = new ArrayList<>(relativeSegments.size());
        Path current = rootReal;
        for (int i = 0; i < relativeSegments.size(); i++) {
            String segName = relativeSegments.get(i);
            boolean isLeaf = (i == relativeSegments.size() - 1);
            Path next = current.resolve(segName);
            if (!next.normalize().equals(next) || !current.equals(next.getParent())) {
                return OpenOutcome.fail(403, "PATH_ESCAPE");
            }
            if (!Files.exists(next, LinkOption.NOFOLLOW_LINKS)) {
                return OpenOutcome.fail(404, "NOT_FOUND");
            }
            if (Files.isSymbolicLink(next)) {
                return OpenOutcome.fail(403, "SYMLINK_REJECTED");
            }
            BasicFileAttributes preAttrs =
                    Files.readAttributes(next, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (preAttrs.isSymbolicLink() || preAttrs.isOther()) {
                return OpenOutcome.fail(403, "SYMLINK_REJECTED");
            }
            if (isLeaf ? !preAttrs.isRegularFile() : !preAttrs.isDirectory()) {
                return OpenOutcome.fail(403, "SYMLINK_REJECTED");
            }
            Path nextReal = next.toRealPath();
            if (!nextReal.startsWith(rootReal) || !nextReal.equals(next)) {
                return OpenOutcome.fail(403, "PATH_ESCAPE");
            }
            preSegments.add(new VerifiedSegment(next, nextReal, preAttrs, isLeaf));
            current = nextReal;
        }

        VerifiedSegment leaf = preSegments.get(preSegments.size() - 1);
        FileChannel channel;
        try {
            channel = openNoFollowChannel(leaf.path());
        } catch (NoSuchFileException missing) {
            return OpenOutcome.fail(404, "NOT_FOUND");
        } catch (UnsupportedOperationException | FileSystemException rejected) {
            return OpenOutcome.fail(403, "SYMLINK_REJECTED");
        }

        boolean safe = false;
        try {
            // Re-verify root and every path segment with NOFOLLOW_LINKS while holding the opened
            // handle (which also holds NOSHARE_DELETE on Windows NTFS).
            if (Files.isSymbolicLink(rootNormalized) || Files.isSymbolicLink(rootReal)) {
                return OpenOutcome.fail(403, "SYMLINK_REJECTED");
            }
            BasicFileAttributes rootAfter =
                    Files.readAttributes(
                            rootReal, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!rootAfter.isDirectory()
                    || rootAfter.isSymbolicLink()
                    || rootAfter.isOther()
                    || !fileKeysCompatible(rootRealAttrs.fileKey(), rootAfter.fileKey())
                    || !rootNormalized.toRealPath().equals(rootReal)) {
                return OpenOutcome.fail(403, "SYMLINK_REJECTED");
            }
            for (VerifiedSegment seg : preSegments) {
                if (Files.isSymbolicLink(seg.path())) {
                    return OpenOutcome.fail(403, "SYMLINK_REJECTED");
                }
                BasicFileAttributes after =
                        Files.readAttributes(
                                seg.path(), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (after.isSymbolicLink() || after.isOther()) {
                    return OpenOutcome.fail(403, "SYMLINK_REJECTED");
                }
                Path afterReal = seg.path().toRealPath();
                if (!afterReal.startsWith(rootReal) || !afterReal.equals(seg.expectedReal())) {
                    return OpenOutcome.fail(403, "PATH_ESCAPE");
                }
                if (seg.isLeaf()) {
                    long openedSize = channel.size();
                    if (!attributesConsistent(seg.preAttrs(), after, openedSize)) {
                        return OpenOutcome.fail(403, "SYMLINK_REJECTED");
                    }
                } else {
                    if (!after.isDirectory()
                            || !fileKeysCompatible(seg.preAttrs().fileKey(), after.fileKey())) {
                        return OpenOutcome.fail(403, "SYMLINK_REJECTED");
                    }
                }
            }
            safe = true;
            return OpenOutcome.ok(contentType, channel);
        } finally {
            if (!safe) {
                closeQuietly(channel);
            }
        }
    }

    private static OpenOption resolveNoShareDeleteOption() {
        try {
            Class<?> cls = Class.forName("com.sun.nio.file.ExtendedOpenOption");
            Object val = cls.getField("NOSHARE_DELETE").get(null);
            return val instanceof OpenOption opt ? opt : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Opens {@code file} for read strictly with {@link LinkOption#NOFOLLOW_LINKS}. Uses
     * {@code ExtendedOpenOption.NOSHARE_DELETE} when supported (e.g. Windows NTFS) to pin the file
     * against delete/rename swaps while open, and NEVER falls back to a link-following open.
     */
    private static FileChannel openNoFollowChannel(Path file) throws IOException {
        if (OPTIONAL_NOSHARE_DELETE != null) {
            try {
                return FileChannel.open(
                        file,
                        StandardOpenOption.READ,
                        LinkOption.NOFOLLOW_LINKS,
                        OPTIONAL_NOSHARE_DELETE);
            } catch (UnsupportedOperationException noShareUnsupported) {
                // Fall through to standard NOFOLLOW_LINKS without NOSHARE_DELETE.
            }
        }
        return FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
    }

    static boolean attributesConsistent(
            BasicFileAttributes pre, BasicFileAttributes post, long openedChannelSize) {
        if (pre == null || post == null || openedChannelSize < 0L) {
            return false;
        }
        if (!pre.isRegularFile() || pre.isSymbolicLink() || pre.isOther()) {
            return false;
        }
        if (!post.isRegularFile() || post.isSymbolicLink() || post.isOther()) {
            return false;
        }
        if (!fileKeysCompatible(pre.fileKey(), post.fileKey())) {
            return false;
        }
        if (pre.size() != openedChannelSize || post.size() != openedChannelSize) {
            return false;
        }
        if (!Objects.equals(pre.lastModifiedTime(), post.lastModifiedTime())) {
            return false;
        }
        if (!Objects.equals(pre.creationTime(), post.creationTime())) {
            return false;
        }
        return true;
    }

    static boolean fileKeysCompatible(Object preKey, Object postKey) {
        if (preKey == null && postKey == null) {
            return true;
        }
        return preKey != null && preKey.equals(postKey);
    }

    static boolean isSafeSingleSegment(String segment) {
        if (segment == null || segment.isEmpty()) {
            return false;
        }
        if (".".equals(segment) || "..".equals(segment)) {
            return false;
        }
        if (segment.indexOf('/') >= 0 || segment.indexOf('\\') >= 0 || segment.indexOf('\0') >= 0) {
            return false;
        }
        try {
            Path p = Path.of(segment);
            return !p.isAbsolute()
                    && p.getNameCount() == 1
                    && p.getFileName().toString().equals(segment);
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    private static void closeQuietly(AutoCloseable resource) {
        if (resource == null) {
            return;
        }
        try {
            resource.close();
        } catch (Exception ignored) {
        }
    }

    private static void closeExchangeQuietly(HttpExchange ex) {
        if (ex == null) {
            return;
        }
        try {
            ex.close();
        } catch (Exception ignored) {
        }
    }

    private boolean tryAcquireSubjectSlot(String subject) {
        boolean[] acquired = {false};
        subjectActiveStreams.compute(
                subject,
                (k, current) -> {
                    int count = current == null ? 0 : current.get();
                    if (count >= maxActivePerSubject) {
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

    private void releaseSubjectSlot(String subject) {
        subjectActiveStreams.computeIfPresent(
                subject,
                (k, current) -> {
                    int remaining = current.decrementAndGet();
                    return remaining <= 0 ? null : current;
                });
    }

    static boolean hasQueryToken(URI uri) {
        if (uri == null) {
            return false;
        }
        String rawQuery = uri.getRawQuery();
        if (rawQuery == null || rawQuery.isEmpty()) {
            return false;
        }
        for (String param : rawQuery.split("&")) {
            if (param.isEmpty()) {
                continue;
            }
            int eq = param.indexOf('=');
            String rawKey = eq >= 0 ? param.substring(0, eq) : param;
            String key;
            try {
                key = URLDecoder.decode(rawKey, StandardCharsets.UTF_8);
            } catch (IllegalArgumentException ex) {
                key = rawKey;
            }
            if ("token".equalsIgnoreCase(key)) {
                return true;
            }
        }
        return false;
    }

    static void applySecurityHeaders(Headers headers) {
        headers.set("Cache-Control", "private, no-store");
        headers.set("CDN-Cache-Control", "no-store");
        headers.set("Cloudflare-CDN-Cache-Control", "no-store");
        headers.set("X-Content-Type-Options", "nosniff");
    }

    private static void writeJson(HttpExchange ex, boolean head, int status, String json)
            throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        Headers rsp = ex.getResponseHeaders();
        applySecurityHeaders(rsp);
        rsp.set("Content-Type", "application/json; charset=utf-8");
        if (head) {
            rsp.set("Content-Length", Integer.toString(bytes.length));
            ex.sendResponseHeaders(status, -1);
            return;
        }
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }
}
