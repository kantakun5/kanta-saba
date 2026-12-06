package dev.fugu.jukebox.http;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.fugu.jukebox.core.security.JukeboxToken;
import dev.fugu.jukebox.core.security.RangeParser;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * Embedded fallback HTTP media server (started ONLY when media.mode == standalone).
 * Reuses JukeboxToken + RangeParser from fugu-jukebox-core with strict Header-Only Bearer auth
 * (?token= rejected!), NOFOLLOW_LINKS symlink defense, and private/no-store cache headers (JB-05/06/07).
 */
public final class StandaloneMediaServer implements AutoCloseable {
    private static final String AUDIO_PREFIX = "/v1/jukebox/audio/";
    private static final String COVER_PREFIX = "/v1/jukebox/cover/";
    private static final int STREAM_BUF_BYTES = 64 * 1024;

    private final Path mediaRoot;
    private final String masterSecret;
    private final String deploymentId;
    private final LongSupplier nowEpochSec;
    private final long maxChunkBytes;
    private final HttpServer server;
    private final ExecutorService executor;

    public StandaloneMediaServer(
            String bindHost,
            int port,
            Path mediaRoot,
            String masterSecret,
            String deploymentId
    ) throws IOException {
        this(bindHost, port, mediaRoot, masterSecret, deploymentId,
                RangeParser.DEFAULT_MAX_CHUNK_BYTES, () -> System.currentTimeMillis() / 1000L);
    }

    public StandaloneMediaServer(
            String bindHost,
            int port,
            Path mediaRoot,
            String masterSecret,
            String deploymentId,
            long maxChunkBytes,
            LongSupplier nowEpochSec
    ) throws IOException {
        this.mediaRoot = Objects.requireNonNull(mediaRoot, "mediaRoot").toAbsolutePath().normalize();
        this.masterSecret = Objects.requireNonNull(masterSecret, "masterSecret");
        this.deploymentId = Objects.requireNonNull(deploymentId, "deploymentId");
        this.maxChunkBytes = Math.max(1L, maxChunkBytes);
        this.nowEpochSec = nowEpochSec != null ? nowEpochSec : () -> System.currentTimeMillis() / 1000L;

        String host = (bindHost == null || bindHost.isBlank()) ? "127.0.0.1" : bindHost.trim();
        this.server = HttpServer.create(new InetSocketAddress(host, port), 64);
        this.executor = new ThreadPoolExecutor(
                4, 16, 30L, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(128),
                r -> {
                    Thread t = new Thread(r, "fugu-jb-standalone-http");
                    t.setDaemon(true);
                    return t;
                }
        );
        this.server.setExecutor(executor);
        this.server.createContext("/v1/jukebox/", this::handleRequest);
        this.server.start();
    }

    public int port() {
        return server.getAddress().getPort();
    }

    public String baseUrl() {
        return "http://127.0.0.1:" + port();
    }

    @Override
    public void close() {
        server.stop(1);
        executor.shutdownNow();
    }

    private void handleRequest(HttpExchange ex) throws IOException {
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
            kind = JukeboxToken.KIND_AUDIO;
            hash = rawPath.substring(AUDIO_PREFIX.length());
        } else if (rawPath.startsWith(COVER_PREFIX)) {
            kind = JukeboxToken.KIND_COVER;
            hash = rawPath.substring(COVER_PREFIX.length());
        } else {
            writeJson(ex, head, 404, "{\"ok\":false,\"code\":\"NOT_FOUND\"}");
            return;
        }
        if (!JukeboxToken.isValidSha256Hex(hash)) {
            writeJson(ex, head, 400, "{\"ok\":false,\"code\":\"BAD_HASH\"}");
            return;
        }

        Headers reqHeaders = ex.getRequestHeaders();
        List<String> authList = reqHeaders.get("Authorization");
        if (authList == null || authList.size() != 1) {
            writeJson(ex, head, 401, "{\"ok\":false,\"code\":\"NO_TOKEN\"}");
            return;
        }
        String auth = authList.get(0);
        if (auth == null || !auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
            writeJson(ex, head, 401, "{\"ok\":false,\"code\":\"NO_TOKEN\"}");
            return;
        }
        String token = auth.substring(7).trim();
        JukeboxToken.VerificationResult vr = JukeboxToken.verify(
                masterSecret, token, deploymentId, hash, kind, nowEpochSec.getAsLong()
        );
        if (!vr.valid()) {
            writeJson(ex, head, 401, "{\"ok\":false,\"code\":\"" + vr.error() + "\"}");
            return;
        }

        OpenResult opened = openMediaFile(kind, hash);
        if (opened.status != 200) {
            writeJson(ex, head, opened.status, "{\"ok\":false,\"code\":\"" + opened.errorCode + "\"}");
            return;
        }

        String etag = "\"" + hash + "\"";
        try (FileChannel ch = opened.channel) {
            long size = ch.size();
            List<String> ifRange = reqHeaders.get("If-Range");
            if (ifRange != null && !ifRange.isEmpty()) {
                if (ifRange.size() > 1 || !etag.equals(ifRange.get(0).trim())) {
                    ex.getResponseHeaders().set("ETag", etag);
                    ex.getResponseHeaders().set("Accept-Ranges", "bytes");
                    writeJson(ex, head, 412, "{\"ok\":false,\"code\":\"PRECONDITION_FAILED\"}");
                    return;
                }
            }
            RangeParser.ParseResult pr = RangeParser.parse(reqHeaders.get("Range"), size, maxChunkBytes);
            switch (pr.status()) {
                case INVALID -> {
                    ex.getResponseHeaders().set("Accept-Ranges", "bytes");
                    ex.getResponseHeaders().set("ETag", etag);
                    writeJson(ex, head, 400, "{\"ok\":false,\"code\":\"INVALID_RANGE\"}");
                    return;
                }
                case UNSATISFIABLE -> {
                    ex.getResponseHeaders().set("Content-Range", pr.contentRangeHeader());
                    ex.getResponseHeaders().set("Accept-Ranges", "bytes");
                    ex.getResponseHeaders().set("ETag", etag);
                    writeJson(ex, head, 416, "{\"ok\":false,\"code\":\"RANGE_NOT_SATISFIABLE\"}");
                    return;
                }
                case NO_RANGE -> {
                    if (size > maxChunkBytes) {
                        // Cap non-range full responses to maxChunkBytes via 206 for audio safety
                        RangeParser.ParseResult capped = RangeParser.ParseResult.valid(0L, maxChunkBytes - 1L, size);
                        sendRange(ex, head, 206, opened.contentType, etag, ch, capped);
                        return;
                    }
                    sendFull(ex, head, opened.contentType, etag, ch, size);
                    return;
                }
                case VALID -> {
                    sendRange(ex, head, 206, opened.contentType, etag, ch, pr);
                    return;
                }
            }
        } catch (IOException ignored) {
            // Client disconnected cleanly
        }
    }

    private static void sendFull(
            HttpExchange ex, boolean head, String contentType, String etag, FileChannel ch, long size
    ) throws IOException {
        Headers rsp = ex.getResponseHeaders();
        applySecurityHeaders(rsp);
        rsp.set("Content-Type", contentType);
        rsp.set("Accept-Ranges", "bytes");
        rsp.set("ETag", etag);
        if (head) {
            rsp.set("Content-Length", Long.toString(size));
            ex.sendResponseHeaders(200, -1);
            return;
        }
        ex.sendResponseHeaders(200, size);
        streamRange(ch, 0L, size, ex.getResponseBody());
    }

    private static void sendRange(
            HttpExchange ex,
            boolean head,
            int status,
            String contentType,
            String etag,
            FileChannel ch,
            RangeParser.ParseResult pr
    ) throws IOException {
        Headers rsp = ex.getResponseHeaders();
        applySecurityHeaders(rsp);
        rsp.set("Content-Type", contentType);
        rsp.set("Accept-Ranges", "bytes");
        rsp.set("ETag", etag);
        rsp.set("Content-Range", pr.contentRangeHeader());
        if (head) {
            rsp.set("Content-Length", Long.toString(pr.contentLength()));
            ex.sendResponseHeaders(status, -1);
            return;
        }
        ex.sendResponseHeaders(status, pr.contentLength());
        streamRange(ch, pr.start(), pr.contentLength(), ex.getResponseBody());
    }

    private static void streamRange(FileChannel ch, long start, long length, OutputStream out) throws IOException {
        byte[] buf = new byte[(int) Math.min(STREAM_BUF_BYTES, Math.max(1L, length))];
        ByteBuffer bb = ByteBuffer.wrap(buf);
        long pos = start;
        long rem = length;
        try (OutputStream target = out) {
            while (rem > 0L) {
                bb.clear();
                bb.limit((int) Math.min(buf.length, rem));
                int n = ch.read(bb, pos);
                if (n < 0) break;
                if (n == 0) continue;
                target.write(buf, 0, n);
                pos += n;
                rem -= n;
            }
        }
    }

    private record OpenResult(int status, String errorCode, String contentType, FileChannel channel) {
        static OpenResult ok(String ct, FileChannel ch) { return new OpenResult(200, "", ct, ch); }
        static OpenResult fail(int st, String code) { return new OpenResult(st, code, "", null); }
    }

    private OpenResult openMediaFile(String kind, String hash) {
        if (JukeboxToken.KIND_AUDIO.equals(kind)) {
            OpenResult ogg = openNoFollow("audio", hash + ".ogg", "audio/ogg");
            if (ogg.status != 404) return ogg;
            return openNoFollow("audio", hash + ".flac", "audio/flac");
        }
        if (JukeboxToken.KIND_COVER.equals(kind)) {
            return openNoFollow("covers", hash + ".png", "image/png");
        }
        return OpenResult.fail(404, "NOT_FOUND");
    }

    private OpenResult openNoFollow(String subDir, String fileName, String contentType) {
        try {
            if (!Files.exists(mediaRoot, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(mediaRoot)) {
                return OpenResult.fail(404, "NOT_FOUND");
            }
            Path rootReal = mediaRoot.toRealPath();
            Path dir = rootReal.resolve(subDir);
            if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
                return OpenResult.fail(404, "NOT_FOUND");
            }
            BasicFileAttributes dirAttrs = Files.readAttributes(dir, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!dirAttrs.isDirectory() || dirAttrs.isSymbolicLink() || dirAttrs.isOther()) {
                return OpenResult.fail(403, "SYMLINK_REJECTED");
            }
            Path dirReal = dir.toRealPath();
            if (!dirReal.startsWith(rootReal) || !dirReal.equals(dir)) {
                return OpenResult.fail(403, "PATH_ESCAPE");
            }
            Path file = dirReal.resolve(fileName);
            if (!file.normalize().equals(file) || !file.getParent().equals(dirReal)) {
                return OpenResult.fail(403, "PATH_ESCAPE");
            }
            if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
                return OpenResult.fail(404, "NOT_FOUND");
            }
            BasicFileAttributes fileAttrs = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (fileAttrs.isSymbolicLink() || fileAttrs.isOther() || !fileAttrs.isRegularFile()) {
                return OpenResult.fail(403, "SYMLINK_REJECTED");
            }
            Path fileReal = file.toRealPath();
            if (!fileReal.startsWith(rootReal) || !fileReal.equals(file)) {
                return OpenResult.fail(403, "PATH_ESCAPE");
            }
            FileChannel ch;
            try {
                ch = FileChannel.open(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
            } catch (UnsupportedOperationException e) {
                ch = FileChannel.open(file, StandardOpenOption.READ);
            }
            boolean safe = false;
            try {
                BasicFileAttributes after = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (after.isSymbolicLink() || after.isOther() || !after.isRegularFile()) {
                    return OpenResult.fail(403, "SYMLINK_REJECTED");
                }
                if (!file.toRealPath().equals(fileReal)) {
                    return OpenResult.fail(403, "PATH_ESCAPE");
                }
                if (fileAttrs.fileKey() != null && after.fileKey() != null
                        && !fileAttrs.fileKey().equals(after.fileKey())) {
                    return OpenResult.fail(403, "SYMLINK_REJECTED");
                }
                safe = true;
                return OpenResult.ok(contentType, ch);
            } finally {
                if (!safe) {
                    try { ch.close(); } catch (IOException ignored) {}
                }
            }
        } catch (NoSuchFileException e) {
            return OpenResult.fail(404, "NOT_FOUND");
        } catch (IOException e) {
            return OpenResult.fail(500, "READ_FAIL");
        }
    }

    private static boolean hasQueryToken(URI uri) {
        String q = uri == null ? null : uri.getRawQuery();
        if (q == null || q.isEmpty()) return false;
        for (String param : q.split("&")) {
            int eq = param.indexOf('=');
            String rawKey = eq >= 0 ? param.substring(0, eq) : param;
            String key;
            try {
                key = URLDecoder.decode(rawKey, StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                key = rawKey;
            }
            if ("token".equalsIgnoreCase(key)) {
                return true;
            }
        }
        return false;
    }

    private static void applySecurityHeaders(Headers rsp) {
        rsp.set("Cache-Control", "private, no-store");
        rsp.set("CDN-Cache-Control", "no-store");
        rsp.set("Cloudflare-CDN-Cache-Control", "no-store");
        rsp.set("X-Content-Type-Options", "nosniff");
    }

    private static void writeJson(HttpExchange ex, boolean head, int status, String json) throws IOException {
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
