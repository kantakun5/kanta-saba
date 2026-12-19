package dev.fugu.blocks.client;

import dev.fugu.contracts.blocks.BlockGenDtos;
import dev.fugu.contracts.blocks.BlockPhysicsSpec;
import dev.fugu.contracts.blocks.BlockWireProtocol;
import dev.fugu.contracts.blocks.CustomBlockContract;
import dev.fugu.contracts.blocks.ModelItemHint;
import dev.fugu.contracts.codec.CanonicalJson;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * BlockGen Worker loopback HTTP client (B-233b design 5.1): literal
 * {@code 127.0.0.1}/{@code [::1]} bases only (enforced by
 * {@link LoopbackGuard} at construction and again per request), redirects
 * never followed, bounded timeouts, secret only in the
 * {@code X-Fugu-Blockgen-Secret} header and never logged together with
 * prompts or PNG bodies.
 *
 * <p>Existing loopback contract used: {@code POST /v1/blockgen/generate},
 * {@code POST /v1/blockgen/cancel}
 * with body {@code {"requestId":..., "reason":"user_cancel"}}. Request JSON
 * uses exactly the Worker's accepted key sets; responses are parsed leniently
 * into {@link WorkerResult} (status/preview/resolution/error fields) because
 * the full AST/PNG payload is consumed by the plugin lane's result boundary,
 * not by this client.
 *
 * <p>Callers (plugin lane) must only dispatch after the generation submit
 * boundary is durable and the runtime handoff permit is held; cancel calls
 * likewise follow the local cancel PRE_BOUNDARY.
 */
public final class WorkerLoopbackClient {

    public static final String SECRET_HEADER = "X-Fugu-Blockgen-Secret";
    public static final String PATH_GENERATE = "/v1/blockgen/generate";
    public static final String PATH_CANCEL = "/v1/blockgen/cancel";
    public static final String DEFAULT_CANCEL_REASON = "user_cancel";
    public static final Duration DEFAULT_TIMEOUT =
            Duration.ofMillis(CustomBlockContract.WORKER_CLIENT_HTTP_TIMEOUT_MS);

    public record WorkerResult(
            int httpStatus,
            String requestId,
            String status,
            String previewSha256,
            String resolution,
            String pngBase64,
            String errorCode,
            String errorMessage,
            String rawBody) {}

    private final URI baseUri;
    private final String secret;
    private final HttpTransportPort transport;
    private final Duration timeout;

    public WorkerLoopbackClient(URI baseUri, String secret, HttpTransportPort transport, Duration timeout) {
        this.baseUri = LoopbackGuard.requireLoopback(Objects.requireNonNull(baseUri, "baseUri"));
        this.secret = secret;
        this.transport = Objects.requireNonNull(transport, "transport");
        this.timeout = timeout == null ? DEFAULT_TIMEOUT : timeout;
    }

    public WorkerLoopbackClient(URI baseUri, String secret) {
        this(baseUri, secret, new JdkHttpTransportPort(DEFAULT_TIMEOUT), DEFAULT_TIMEOUT);
    }

    public URI baseUri() {
        return baseUri;
    }

    public CompletableFuture<WorkerResult> generate(BlockGenDtos.GenerateRequest request) {
        Objects.requireNonNull(request, "request");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("requestId", request.requestId());
        if (request.draftId() != null) {
            body.put("draftId", request.draftId());
        }
        body.put("playerKey", request.playerKey());
        body.put("draftRev", request.draftRev());
        body.put("prompt", request.prompt());
        body.put("resolution", request.resolution().name());
        body.put("physics", physicsMap(request.physics()));
        body.put("deadlineEpochMs", request.deadlineEpochMs());
        if (request.effort() != null) {
            body.put("effort", request.effort().wireName());
        }
        if (request.itemCatalog() != null && !request.itemCatalog().isEmpty()) {
            body.put("itemCatalog", itemCatalogList(request.itemCatalog()));
        }
        return post(PATH_GENERATE, body);
    }

    public CompletableFuture<WorkerResult> cancel(String requestId, String reason) {
        if (requestId == null || requestId.isBlank()) {
            throw new IllegalArgumentException("requestId must not be blank");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("requestId", requestId);
        body.put("reason", reason == null ? DEFAULT_CANCEL_REASON : reason);
        return post(PATH_CANCEL, body);
    }

    private CompletableFuture<WorkerResult> post(String path, Map<String, Object> bodyMap) {
        URI uri = LoopbackGuard.resolve(baseUri, path);
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "application/json; charset=utf-8");
        if (secret != null && !secret.isEmpty()) {
            headers.put(SECRET_HEADER, secret);
        }
        byte[] body = CanonicalJson.encode(bodyMap).getBytes(StandardCharsets.UTF_8);
        HttpTransportPort.Request request = new HttpTransportPort.Request("POST", uri, headers, body);
        CompletableFuture<HttpTransportPort.Response> sent = Objects.requireNonNull(
                transport.send(request), "transport returned null future");
        return sent.orTimeout(timeout.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS)
                .thenApply(resp -> parseResult(resp.statusCode(), resp.body()));
    }

    private static List<Object> itemCatalogList(List<ModelItemHint> itemCatalog) {
        List<Object> list = new ArrayList<>(itemCatalog.size());
        for (ModelItemHint hint : itemCatalog) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", hint.id());
            m.put("name", hint.name());
            m.put("colorRgb", (long) hint.colorRgb());
            list.add(m);
        }
        return list;
    }

    private static Map<String, Object> physicsMap(BlockPhysicsSpec physics) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("renderLayer", physics.renderLayer().name());
        m.put("lightLevel", (long) physics.lightLevel());
        m.put("redstoneConductive", physics.redstoneConductive());
        m.put("toolKind", physics.toolKind().name());
        m.put("hardnessTier", physics.hardnessTier().name());
        m.put("blastTier", physics.blastTier().name());
        m.put("pistonPolicy", physics.pistonPolicy().name());
        return m;
    }

    static WorkerResult parseResult(int httpStatus, String body) {
        String requestId = null;
        String status = null;
        String previewSha256 = null;
        String resolution = null;
        String pngBase64 = null;
        String errorCode = null;
        String errorMessage = null;
        if (body != null && !body.isBlank()) {
            try {
                Object parsed = BlockWireProtocol.parseStrictJson(body);
                if (parsed instanceof Map<?, ?> map) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> m = (Map<String, Object>) map;
                    requestId = asString(m.get("requestId"));
                    status = asString(m.get("status"));
                    previewSha256 = asString(m.get("previewSha256"));
                    resolution = asString(m.get("resolution"));
                    pngBase64 = asString(m.get("pngBase64"));
                    errorCode = asString(m.get("errorCode"));
                    errorMessage = asString(m.get("errorMessage"));
                }
            } catch (RuntimeException ignored) {
                // Non-JSON error bodies keep the raw text only.
            }
        }
        return new WorkerResult(httpStatus, requestId, status, previewSha256, resolution,
                pngBase64, errorCode, errorMessage, body);
    }

    private static String asString(Object value) {
        return value instanceof String s ? s : null;
    }
}
