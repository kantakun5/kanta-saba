package dev.fugu.media.gateway;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import dev.fugu.contracts.blocks.CustomBlockContract;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;

/**
 * Loopback-only, authorize-first HTTP handler for Block Studio textures (B-233 Lane A3).
 *
 * <p>Routes under {@code /v1/blocks/textures/}: authenticated {@code PUT}/{@code DELETE} via
 * {@code X-Fugu-Media-Secret} (plus {@code X-Fugu-Owner-Uuid} for draft PUT), and
 * {@code GET}/{@code HEAD} gated by a {@link BlockTextureReadToken} bearer token. Token
 * verification (signature, audience, deployment, expiry, scope/target binding) always runs
 * before any existence, metadata, LRU or {@code 304} lookup. Draft reads for non-owners and
 * missing drafts return one uniform {@code 403 FORBIDDEN} so existence/expiry never leak.
 */
public final class BlockTextureHandler implements HttpHandler {
    public static final String PREFIX = "/v1/blocks/textures/";
    public static final String WORLD_CACHE_CONTROL = "private, max-age=300, must-revalidate";
    public static final String DRAFT_CACHE_CONTROL = "private, no-store";

    private final BlockTextureStore store;
    private final byte[] secretUtf8;
    private final byte[] derivedKey;
    private final String deploymentId;
    private final int maxConcurrentGlobal;
    private final int maxConcurrentPerSubject;
    private final LongSupplier nowEpochSec;
    private final Semaphore globalReadGate;
    private final ConcurrentHashMap<String, AtomicInteger> subjectReadCounts =
            new ConcurrentHashMap<>();
    private volatile Runnable beforeServeHook;

    public BlockTextureHandler(BlockTextureStore store, String masterSecret, String deploymentId) {
        this(
                store,
                BlockTextureReadToken.deriveKey(masterSecret),
                masterSecret,
                deploymentId,
                CustomBlockContract.GATEWAY_MAX_CONCURRENT_READS_GLOBAL,
                CustomBlockContract.GATEWAY_MAX_CONCURRENT_READS_PER_SUBJECT,
                () -> System.currentTimeMillis() / 1000L);
    }

    BlockTextureHandler(
            BlockTextureStore store,
            byte[] derivedKey,
            String masterSecret,
            String deploymentId,
            int maxConcurrentGlobal,
            int maxConcurrentPerSubject,
            LongSupplier nowEpochSec) {
        this.store = Objects.requireNonNull(store, "store");
        this.derivedKey = Objects.requireNonNull(derivedKey, "derivedKey").clone();
        this.secretUtf8 =
                Objects.requireNonNull(masterSecret, "masterSecret")
                        .getBytes(StandardCharsets.UTF_8);
        this.deploymentId = Objects.requireNonNull(deploymentId, "deploymentId");
        this.maxConcurrentGlobal = Math.max(1, maxConcurrentGlobal);
        this.maxConcurrentPerSubject = Math.max(1, maxConcurrentPerSubject);
        this.globalReadGate = new Semaphore(this.maxConcurrentGlobal, true);
        this.nowEpochSec = Objects.requireNonNull(nowEpochSec, "nowEpochSec");
    }

    /** Test hook invoked while holding a read slot, immediately before serving bytes. */
    void setBeforeServeHook(Runnable hook) {
        this.beforeServeHook = hook;
    }

    int activeGlobalReads() {
        return maxConcurrentGlobal - globalReadGate.availablePermits();
    }

    int activeSubjectReads(String subject) {
        AtomicInteger c = subjectReadCounts.get(subject);
        return c == null ? 0 : c.get();
    }

    @Override
    public void handle(HttpExchange ex) throws IOException {
        try {
            handleInternal(ex);
        } finally {
            try {
                ex.close();
            } catch (Exception ignored) {
            }
        }
    }

    private void handleInternal(HttpExchange ex) throws IOException {
        boolean head = "HEAD".equalsIgnoreCase(ex.getRequestMethod());
        // Loopback-only transport gate.
        InetSocketAddress remote = ex.getRemoteAddress();
        if (remote == null
                || remote.getAddress() == null
                || !remote.getAddress().isLoopbackAddress()) {
            writeJson(ex, head, 403, "FORBIDDEN");
            return;
        }
        URI uri = ex.getRequestURI();
        // Query-string tokens are forbidden outright, before any other authorization work.
        if (hasQueryToken(uri)) {
            writeJson(ex, head, 401, "QUERY_TOKEN_FORBIDDEN");
            return;
        }
        String rawPath = uri == null ? null : uri.getRawPath();
        if (rawPath == null || !rawPath.startsWith(PREFIX)) {
            writeJson(ex, head, 404, "NOT_FOUND");
            return;
        }
        String rest = rawPath.substring(PREFIX.length());
        if (rest.isEmpty()) {
            writeJson(ex, head, 404, "NOT_FOUND");
            return;
        }
        String[] parts = rest.split("/", -1);
        String method = ex.getRequestMethod();

        if ("world".equals(parts[0])) {
            if (parts.length != 2 || parts[1].isEmpty()) {
                writeJson(ex, head, 404, "NOT_FOUND");
                return;
            }
            String sha256 = parts[1];
            if ("PUT".equalsIgnoreCase(method)) {
                handlePutWorld(ex, sha256);
            } else if ("GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method)) {
                handleGetWorld(ex, head, sha256);
            } else {
                ex.getResponseHeaders().set("Allow", "PUT, GET, HEAD");
                writeJson(ex, head, 405, "METHOD");
            }
            return;
        }

        if ("draft".equals(parts[0])) {
            if (parts.length == 2 && !parts[1].isEmpty()) {
                String draftId = parts[1];
                if ("DELETE".equalsIgnoreCase(method)) {
                    handleDeleteDraft(ex, draftId);
                } else {
                    ex.getResponseHeaders().set("Allow", "DELETE");
                    writeJson(ex, head, 405, "METHOD");
                }
                return;
            }
            if (parts.length == 3 && !parts[1].isEmpty() && !parts[2].isEmpty()) {
                String draftId = parts[1];
                String sha256 = parts[2];
                if ("PUT".equalsIgnoreCase(method)) {
                    handlePutDraft(ex, draftId, sha256);
                } else if ("GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method)) {
                    handleGetDraft(ex, head, draftId, sha256);
                } else {
                    ex.getResponseHeaders().set("Allow", "PUT, GET, HEAD");
                    writeJson(ex, head, 405, "METHOD");
                }
                return;
            }
            writeJson(ex, head, 404, "NOT_FOUND");
            return;
        }

        writeJson(ex, head, 404, "NOT_FOUND");
    }

    // ------------------------------------------------------------------ PUT / DELETE

    private void handlePutWorld(HttpExchange ex, String sha256) throws IOException {
        if (!isSecretValid(ex)) {
            writeJson(ex, false, 401, "UNAUTHORIZED");
            return;
        }
        if (!BlockTextureStore.isValidSha256(sha256)) {
            writeJson(ex, false, 400, "INVALID_SHA256");
            return;
        }
        byte[] body = readBodyLimited(ex);
        if (body == null) {
            writeJson(ex, false, 413, "PNG_SIZE_LIMIT_EXCEEDED");
            return;
        }
        try {
            BlockTextureStore.PutResult result = store.putWorld(sha256, body);
            writeJson(
                    ex,
                    false,
                    200,
                    "{\"ok\":true,\"sha256\":\""
                            + result.sha256()
                            + "\",\"bytes\":"
                            + result.bytes()
                            + "}");
        } catch (BlockTextureStore.BlockTextureException be) {
            writeJson(ex, false, be.status(), be.code());
        } catch (IOException ioe) {
            writeJson(ex, false, 500, "INTERNAL_ERROR");
        }
    }

    private void handlePutDraft(HttpExchange ex, String draftId, String sha256) throws IOException {
        if (!isSecretValid(ex)) {
            writeJson(ex, false, 401, "UNAUTHORIZED");
            return;
        }
        if (!BlockTextureStore.isValidDraftId(draftId)) {
            writeJson(ex, false, 400, "INVALID_ARGUMENT");
            return;
        }
        if (!BlockTextureStore.isValidSha256(sha256)) {
            writeJson(ex, false, 400, "INVALID_SHA256");
            return;
        }
        List<String> ownerHeaders = ex.getRequestHeaders().get("X-Fugu-Owner-Uuid");
        String owner =
                ownerHeaders == null || ownerHeaders.size() != 1
                        ? null
                        : BlockTextureReadToken.canonicalUuid(ownerHeaders.get(0));
        if (owner == null) {
            writeJson(ex, false, 400, "INVALID_UUID");
            return;
        }
        byte[] body = readBodyLimited(ex);
        if (body == null) {
            writeJson(ex, false, 413, "PNG_SIZE_LIMIT_EXCEEDED");
            return;
        }
        try {
            BlockTextureStore.PutResult result = store.putDraft(draftId, owner, sha256, body);
            writeJson(
                    ex,
                    false,
                    200,
                    "{\"ok\":true,\"draftId\":\""
                            + result.draftId()
                            + "\",\"sha256\":\""
                            + result.sha256()
                            + "\",\"bytes\":"
                            + result.bytes()
                            + ",\"expiresEpochSec\":"
                            + result.expiresEpochSec()
                            + "}");
        } catch (BlockTextureStore.BlockTextureException be) {
            writeJson(ex, false, be.status(), be.code());
        } catch (IOException ioe) {
            writeJson(ex, false, 500, "INTERNAL_ERROR");
        }
    }

    private void handleDeleteDraft(HttpExchange ex, String draftId) throws IOException {
        if (!isSecretValid(ex)) {
            writeJson(ex, false, 401, "UNAUTHORIZED");
            return;
        }
        if (!BlockTextureStore.isValidDraftId(draftId)) {
            writeJson(ex, false, 400, "INVALID_ARGUMENT");
            return;
        }
        try {
            boolean deleted = store.deleteDraft(draftId);
            if (!deleted) {
                writeJson(ex, false, 404, "NOT_FOUND");
                return;
            }
            writeJson(ex, false, 200, "{\"ok\":true,\"deleted\":true}");
        } catch (BlockTextureStore.BlockTextureException be) {
            writeJson(ex, false, be.status(), be.code());
        } catch (IOException ioe) {
            writeJson(ex, false, 500, "INTERNAL_ERROR");
        }
    }

    // ------------------------------------------------------------------ GET / HEAD

    private void handleGetWorld(HttpExchange ex, boolean head, String sha256) throws IOException {
        BlockTextureReadToken.Result verified =
                authenticateRead(ex, head, BlockTextureReadToken.SCOPE_WORLD, null, sha256);
        if (verified == null) {
            return; // Error response already written.
        }
        String subject = verified.claims().orElseThrow().subject();
        ReadSlot slot = tryAcquireReadSlot(ex, head, subject);
        if (slot == null) {
            return;
        }
        try {
            Runnable hook = beforeServeHook;
            if (hook != null) {
                hook.run();
            }
            byte[] data;
            try {
                java.util.Optional<byte[]> found = store.getWorldBytes(sha256);
                if (found.isEmpty()) {
                    writeJson(ex, head, 404, "NOT_FOUND");
                    return;
                }
                data = found.get();
            } catch (BlockTextureStore.BlockTextureException be) {
                writeJson(ex, head, be.status(), be.code());
                return;
            } catch (IOException ioe) {
                writeJson(ex, head, 500, "INTERNAL_ERROR");
                return;
            }
            Headers rsp = ex.getResponseHeaders();
            rsp.set("Content-Type", "image/png");
            rsp.set("Cache-Control", WORLD_CACHE_CONTROL);
            rsp.set("ETag", "\"" + sha256 + "\"");
            rsp.set("X-Content-Type-Options", "nosniff");
            if (ifNoneMatchMatches(ex.getRequestHeaders().getFirst("If-None-Match"), sha256)) {
                ex.sendResponseHeaders(304, -1);
                return;
            }
            if (head) {
                rsp.set("Content-Length", Integer.toString(data.length));
                ex.sendResponseHeaders(200, -1);
                return;
            }
            ex.sendResponseHeaders(200, data.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(data);
            }
        } finally {
            slot.close();
        }
    }

    private void handleGetDraft(HttpExchange ex, boolean head, String draftId, String sha256)
            throws IOException {
        BlockTextureReadToken.Result verified =
                authenticateRead(ex, head, BlockTextureReadToken.SCOPE_DRAFT, draftId, sha256);
        if (verified == null) {
            return;
        }
        String subject = verified.claims().orElseThrow().subject();
        ReadSlot slot = tryAcquireReadSlot(ex, head, subject);
        if (slot == null) {
            return;
        }
        try {
            Runnable hook = beforeServeHook;
            if (hook != null) {
                hook.run();
            }
            BlockTextureStore.DraftReadResult result;
            try {
                result = store.readDraft(subject, draftId, sha256);
            } catch (BlockTextureStore.BlockTextureException be) {
                // Uniform forbidden body for every store-level refusal on drafts.
                writeJson(ex, head, 403, "FORBIDDEN");
                return;
            } catch (IOException ioe) {
                writeJson(ex, head, 500, "INTERNAL_ERROR");
                return;
            }
            switch (result.status()) {
                case OK -> {
                    byte[] data = result.bytes();
                    Headers rsp = ex.getResponseHeaders();
                    rsp.set("Content-Type", "image/png");
                    rsp.set("Cache-Control", DRAFT_CACHE_CONTROL);
                    rsp.set("X-Content-Type-Options", "nosniff");
                    if (head) {
                        rsp.set("Content-Length", Integer.toString(data.length));
                        ex.sendResponseHeaders(200, -1);
                        return;
                    }
                    ex.sendResponseHeaders(200, data.length);
                    try (OutputStream os = ex.getResponseBody()) {
                        os.write(data);
                    }
                }
                case FORBIDDEN_UNIFORM -> writeJson(ex, head, 403, "FORBIDDEN");
                case EXPIRED_OWN -> writeJson(ex, head, 410, "DRAFT_EXPIRED");
                case NOT_FOUND -> writeJson(ex, head, 404, "NOT_FOUND");
            }
        } finally {
            slot.close();
        }
    }

    /**
     * Authorize-first read authentication. Returns claims on success, or null after writing the
     * error response (401 for missing/invalid/expired token, 403 for scope/target mismatch).
     * Runs strictly before existence, metadata, cache and conditional-request handling.
     */
    private BlockTextureReadToken.Result authenticateRead(
            HttpExchange ex, boolean head, String expectedScope, String expectedDraftId, String sha256)
            throws IOException {
        Headers req = ex.getRequestHeaders();
        List<String> authHeaders = req.get("Authorization");
        if (authHeaders == null || authHeaders.size() != 1) {
            writeJson(ex, head, 401, "TOKEN_INVALID");
            return null;
        }
        String auth = authHeaders.get(0);
        if (auth == null || !auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
            writeJson(ex, head, 401, "TOKEN_INVALID");
            return null;
        }
        String token = auth.substring(7).trim();
        BlockTextureReadToken.Result parsed =
                BlockTextureReadToken.verify(
                        derivedKey,
                        token,
                        deploymentId,
                        expectedScope,
                        expectedDraftId,
                        sha256,
                        nowEpochSec.getAsLong());
        if (!parsed.ok()) {
            String err = parsed.error().orElse("bad_token");
            if ("expired".equals(err)) {
                writeJson(ex, head, 401, "TOKEN_EXPIRED");
            } else if ("scope_mismatch".equals(err) || "target_mismatch".equals(err)) {
                writeJson(ex, head, 403, "FORBIDDEN");
            } else {
                writeJson(ex, head, 401, "TOKEN_INVALID");
            }
            return null;
        }
        return parsed;
    }

    // ------------------------------------------------------------------ read slots

    private final class ReadSlot implements AutoCloseable {
        private final String subject;
        private final AtomicBoolean released = new AtomicBoolean(false);

        ReadSlot(String subject) {
            this.subject = subject;
        }

        @Override
        public void close() {
            if (released.compareAndSet(false, true)) {
                globalReadGate.release();
                releaseSubjectSlot(subject);
            }
        }
    }

    private ReadSlot tryAcquireReadSlot(HttpExchange ex, boolean head, String subject)
            throws IOException {
        if (!tryAcquireSubjectSlot(subject)) {
            ex.getResponseHeaders().set("Retry-After", "1");
            writeJson(ex, head, 429, "READ_CONCURRENCY_LIMIT");
            return null;
        }
        if (!globalReadGate.tryAcquire()) {
            releaseSubjectSlot(subject);
            ex.getResponseHeaders().set("Retry-After", "1");
            writeJson(ex, head, 429, "READ_CONCURRENCY_LIMIT");
            return null;
        }
        return new ReadSlot(subject);
    }

    private boolean tryAcquireSubjectSlot(String subject) {
        boolean[] acquired = {false};
        subjectReadCounts.compute(
                subject,
                (k, current) -> {
                    int count = current == null ? 0 : current.get();
                    if (count >= maxConcurrentPerSubject) {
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
        subjectReadCounts.computeIfPresent(
                subject,
                (k, current) -> {
                    int remaining = current.decrementAndGet();
                    return remaining <= 0 ? null : current;
                });
    }

    // ------------------------------------------------------------------ helpers

    private boolean isSecretValid(HttpExchange ex) {
        List<String> supplied = ex.getRequestHeaders().get("X-Fugu-Media-Secret");
        if (supplied == null || supplied.size() != 1 || supplied.get(0) == null) {
            return false;
        }
        return MessageDigest.isEqual(
                supplied.get(0).getBytes(StandardCharsets.UTF_8), secretUtf8);
    }

    /** Reads up to MAX_PNG_BYTES+1; returns null when the body exceeds the PNG cap. */
    private byte[] readBodyLimited(HttpExchange ex) throws IOException {
        String length = ex.getRequestHeaders().getFirst("Content-Length");
        if (length != null) {
            try {
                if (Long.parseLong(length) > CustomBlockContract.MAX_PNG_BYTES) {
                    // Still drain is unnecessary; caller responds 413 and exchange closes.
                    return null;
                }
            } catch (NumberFormatException ignored) {
                // Body reader below enforces the cap.
            }
        }
        try (InputStream in = ex.getRequestBody()) {
            byte[] raw = in.readNBytes(CustomBlockContract.MAX_PNG_BYTES + 1);
            if (raw.length > CustomBlockContract.MAX_PNG_BYTES) {
                return null;
            }
            return raw;
        }
    }

    static boolean ifNoneMatchMatches(String headerValue, String sha256) {
        if (headerValue == null || headerValue.isBlank()) {
            return false;
        }
        String quoted = "\"" + sha256 + "\"";
        for (String part : headerValue.split(",")) {
            String candidate = part.trim();
            if (candidate.startsWith("W/")) {
                candidate = candidate.substring(2).trim();
            }
            if (candidate.equals("*") || candidate.equals(quoted) || candidate.equals(sha256)) {
                return true;
            }
        }
        return false;
    }

    static boolean hasQueryToken(URI uri) {
        if (uri == null) {
            return false;
        }
        String rawQuery = uri.getRawQuery();
        if (rawQuery == null || rawQuery.isEmpty()) {
            return false;
        }
        String lower = rawQuery.toLowerCase(java.util.Locale.ROOT);
        // Spec: any "token=" occurrence (case-insensitive) in the query is forbidden. The
        // parameter-name parse below additionally catches URL-encoded token keys.
        if (lower.contains("token=")) {
            return true;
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

    /** Writes {@code {"ok":false,"code":"<code>"}} unless {@code code} is already raw JSON. */
    private void writeJson(HttpExchange ex, boolean head, int status, String code)
            throws IOException {
        String json = code.startsWith("{") ? code : "{\"ok\":false,\"code\":\"" + code + "\"}";
        writeJsonRaw(ex, head, status, json);
    }

    private void writeJsonRaw(HttpExchange ex, boolean head, int status, String json)
            throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        Headers rsp = ex.getResponseHeaders();
        rsp.set("Cache-Control", "private, no-store");
        rsp.set("X-Content-Type-Options", "nosniff");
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
