package dev.fugu.blocks.client;

import dev.fugu.contracts.blocks.BlockTextureTokenFormat;
import dev.fugu.contracts.blocks.CustomBlockContract;
import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * Media Gateway block-texture loopback client (B-233b design 5.1,
 * {@code EXTERNAL_ASSET} boundary): literal loopback bases only, redirects
 * never followed, {@code X-Fugu-Media-Secret} server-to-server auth
 * (plus {@code X-Fugu-Owner-Uuid} on draft PUT, bearer read token on
 * HEAD/GET probes). Existing routes: {@code PUT/HEAD
 * /v1/blocks/textures/world/<sha>}, {@code PUT/HEAD
 * /v1/blocks/textures/draft/<draftId>/<sha>}, {@code DELETE
 * /v1/blocks/textures/draft/<draftId>}.
 *
 * <p>Frozen client-side contracts:
 * <ul>
 *   <li>Shared world SHA non-rewind: when the status port reports a confirmed
 *       asset ({@code UPLOADED_REFERENCED}/{@code ORPHAN_UNRECLAIMED}) or an
 *       unconfirmed {@code PUT_UNKNOWN}, a world PUT is refused before any
 *       recording or send — reuse is proven by HEAD/disk probe instead.</li>
 *   <li>Before every world PUT that is sent, the
 *       {@link EverPutSubmittedPort} is invoked (the durable
 *       {@code ever_put_submitted=1}/{@code PUT_SUBMITTED} PRE_BOUNDARY write);
 *       if the port throws, nothing is sent.</li>
 *   <li>Draft DELETE sends nothing unless the delete-precondition port
 *       confirms the target set was frozen and marked {@code SUBMITTED};
 *       this client itself never decrements any physical inventory before
 *       the proved-absence commit (that diff belongs to
 *       {@code DraftLifecycleService}).</li>
 * </ul>
 */
public final class GatewayTextureClient {

    public static final String MEDIA_SECRET_HEADER = "X-Fugu-Media-Secret";
    public static final String OWNER_HEADER = "X-Fugu-Owner-Uuid";
    public static final String PREFIX = "/v1/blocks/textures/";
    public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(30);
    private static final Set<String> CONFIRMED_STATUSES = Set.of("UPLOADED_REFERENCED", "ORPHAN_UNRECLAIMED");

    /** Durable pre-send recording port (plugin lane DB write). */
    public interface EverPutSubmittedPort {
        void recordWorldPutSubmitted(String sha256);
    }

    /** Current {@code world_texture_assets.asset_status} lookup, or null. */
    public interface WorldAssetStatusPort {
        String worldAssetStatus(String sha256);
    }

    /** True only when the draft target set is frozen + SUBMITTED (DELETE PRE). */
    public interface DeletePreparedPort {
        boolean isDeletePrepared(String draftId);
    }

    public record GatewayResult(int httpStatus, String body) {
        public boolean ok() {
            return httpStatus >= 200 && httpStatus < 300;
        }

        public boolean notFound() {
            return httpStatus == 404;
        }
    }

    private final URI baseUri;
    private final String mediaSecret;
    private final HttpTransportPort transport;
    private final Duration timeout;
    private final EverPutSubmittedPort everPutPort;
    private final WorldAssetStatusPort worldStatusPort;
    private final DeletePreparedPort deletePreparedPort;

    public GatewayTextureClient(
            URI baseUri,
            String mediaSecret,
            HttpTransportPort transport,
            Duration timeout,
            EverPutSubmittedPort everPutPort,
            WorldAssetStatusPort worldStatusPort,
            DeletePreparedPort deletePreparedPort) {
        this.baseUri = LoopbackGuard.requireLoopback(Objects.requireNonNull(baseUri, "baseUri"));
        this.mediaSecret = mediaSecret;
        this.transport = Objects.requireNonNull(transport, "transport");
        this.timeout = timeout == null ? DEFAULT_TIMEOUT : timeout;
        // Guard ports are mandatory: shared-SHA protection, ever_put_submitted
        // pre-recording and DELETE PRE checks can never be configured away.
        // There is deliberately no bypass constructor without them.
        this.everPutPort = Objects.requireNonNull(everPutPort, "everPutPort");
        this.worldStatusPort = Objects.requireNonNull(worldStatusPort, "worldStatusPort");
        this.deletePreparedPort = Objects.requireNonNull(deletePreparedPort, "deletePreparedPort");
    }

    public URI baseUri() {
        return baseUri;
    }

    /** PUT a new world texture. Refuses confirmed/unknown shared SHAs (no rewind). */
    public CompletableFuture<GatewayResult> putWorld(String sha256, byte[] pngBytes) {
        requireSha(sha256);
        requirePng(pngBytes);
        String status = worldStatusPort.worldAssetStatus(sha256);
        if (status != null && CONFIRMED_STATUSES.contains(status)) {
            throw new IllegalStateException(
                    "shared world SHA is confirmed (" + status + "); PUT rewind refused: " + sha256);
        }
        if ("PUT_UNKNOWN".equals(status)) {
            throw new IllegalStateException("world SHA is PUT_UNKNOWN; reuse/PUT refused: " + sha256);
        }
        // Durable ever_put_submitted recording strictly before the send.
        everPutPort.recordWorldPutSubmitted(sha256);
        Map<String, String> headers = secretHeaders();
        headers.put("Content-Type", "image/png");
        return send(new HttpTransportPort.Request(
                "PUT", LoopbackGuard.resolve(baseUri, PREFIX + "world/" + sha256), headers, pngBytes));
    }

    public CompletableFuture<GatewayResult> putDraft(
            String draftId, String sha256, byte[] pngBytes, String ownerUuid) {
        if (!BlockTextureTokenFormat.isValidDraftId(draftId)) {
            throw new IllegalArgumentException("draftId must match [a-z0-9_-]{3,64}");
        }
        requireSha(sha256);
        requirePng(pngBytes);
        if (!CustomBlockContract.isValidCanonicalUuid(ownerUuid)) {
            throw new IllegalArgumentException("ownerUuid must be a canonical lowercase UUID");
        }
        Map<String, String> headers = secretHeaders();
        headers.put("Content-Type", "image/png");
        headers.put(OWNER_HEADER, ownerUuid);
        return send(new HttpTransportPort.Request(
                "PUT", LoopbackGuard.resolve(baseUri, PREFIX + "draft/" + draftId + "/" + sha256),
                headers, pngBytes));
    }

    /** DELETE a whole draft directory; only after DELETE PRE is prepared. */
    public CompletableFuture<GatewayResult> deleteDraft(String draftId) {
        if (!BlockTextureTokenFormat.isValidDraftId(draftId)) {
            throw new IllegalArgumentException("draftId must match [a-z0-9_-]{3,64}");
        }
        if (!deletePreparedPort.isDeletePrepared(draftId)) {
            throw new IllegalStateException(
                    "draft DELETE refused: target set not frozen/SUBMITTED for " + draftId);
        }
        return send(new HttpTransportPort.Request(
                "DELETE", LoopbackGuard.resolve(baseUri, PREFIX + "draft/" + draftId),
                secretHeaders(), null));
    }

    /** HEAD probe with a Paper-issued read bearer token (no secret header). */
    public CompletableFuture<GatewayResult> headWorld(String sha256, String bearerToken) {
        requireSha(sha256);
        Map<String, String> headers = new LinkedHashMap<>();
        if (bearerToken != null && !bearerToken.isEmpty()) {
            headers.put("Authorization", "Bearer " + bearerToken);
        }
        return send(new HttpTransportPort.Request(
                "HEAD", LoopbackGuard.resolve(baseUri, PREFIX + "world/" + sha256), headers, null));
    }

    public CompletableFuture<GatewayResult> headDraft(String draftId, String sha256, String bearerToken) {
        if (!BlockTextureTokenFormat.isValidDraftId(draftId)) {
            throw new IllegalArgumentException("draftId must match [a-z0-9_-]{3,64}");
        }
        requireSha(sha256);
        Map<String, String> headers = new LinkedHashMap<>();
        if (bearerToken != null && !bearerToken.isEmpty()) {
            headers.put("Authorization", "Bearer " + bearerToken);
        }
        return send(new HttpTransportPort.Request(
                "HEAD", LoopbackGuard.resolve(baseUri, PREFIX + "draft/" + draftId + "/" + sha256),
                headers, null));
    }

    private CompletableFuture<GatewayResult> send(HttpTransportPort.Request request) {
        CompletableFuture<HttpTransportPort.Response> sent = Objects.requireNonNull(
                transport.send(request), "transport returned null future");
        return sent.orTimeout(timeout.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS)
                .thenApply(resp -> new GatewayResult(resp.statusCode(), resp.body()));
    }

    private Map<String, String> secretHeaders() {
        Map<String, String> headers = new LinkedHashMap<>();
        if (mediaSecret != null && !mediaSecret.isEmpty()) {
            headers.put(MEDIA_SECRET_HEADER, mediaSecret);
        }
        return headers;
    }

    private static void requireSha(String sha256) {
        if (!CustomBlockContract.isValidSha256(sha256)) {
            throw new IllegalArgumentException("sha256 must be 64 lowercase hex chars");
        }
    }

    private static void requirePng(byte[] pngBytes) {
        if (pngBytes == null || pngBytes.length < 1 || pngBytes.length > CustomBlockContract.MAX_PNG_BYTES) {
            throw new IllegalArgumentException(
                    "pngBytes length must be 1.." + CustomBlockContract.MAX_PNG_BYTES);
        }
    }
}
